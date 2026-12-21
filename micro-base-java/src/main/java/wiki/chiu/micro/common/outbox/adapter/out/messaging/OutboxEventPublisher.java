package wiki.chiu.micro.common.outbox.adapter.out.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

import wiki.chiu.micro.common.outbox.application.OutboxLockNames;
import wiki.chiu.micro.common.outbox.application.model.OutboxRecord;
import wiki.chiu.micro.common.outbox.application.port.out.OutboxStore;
import wiki.chiu.micro.common.outbox.domain.OutboxProducer;
import wiki.chiu.micro.common.scheduling.RedisTaskLock;

public class OutboxEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxEventPublisher.class);

    private final OutboxStore store;
    private final RabbitTemplate rabbitTemplate;
    private final RedisTaskLock taskLock;
    private final OutboxProducer producer;
    private final int batchSize;
    private final long confirmTimeoutMillis;
    private final String defaultExchange;
    private final Map<String, String> eventExchanges;
    private final ExecutorService publisherExecutor;
    private final Counter published;
    private final Counter failures;
    private final Counter lockMisses;
    private final Counter scans;
    private final Counter emptyScans;
    private final AtomicBoolean signalled = new AtomicBoolean(true);
    private long idleMillis;
    private long nextScan;
    private final AtomicLong retryAt = new AtomicLong(Long.MAX_VALUE);

    public OutboxEventPublisher(
        OutboxStore store,
        RabbitTemplate rabbitTemplate,
        RedisTaskLock taskLock,
        OutboxProducer producer,
        int batchSize,
        int publisherConcurrency,
        long confirmTimeoutMillis,
        String defaultExchange,
        Map<String, String> eventExchanges,
        MeterRegistry meterRegistry) {
        this.store = store;
        this.rabbitTemplate = rabbitTemplate;
        this.taskLock = taskLock;
        this.producer = producer;
        this.batchSize = batchSize;
        this.confirmTimeoutMillis = confirmTimeoutMillis;
        this.defaultExchange = defaultExchange;
        this.eventExchanges = Map.copyOf(eventExchanges);
        this.publisherExecutor =
            Executors.newFixedThreadPool(
                publisherConcurrency,
                Thread.ofVirtual()
                    .name("outbox-" + producer.name().toLowerCase() + "-", 0)
                    .factory());
        this.published = counter(meterRegistry, "megalith.outbox.published");
        this.failures = counter(meterRegistry, "megalith.outbox.publish.failures");
        this.lockMisses = counter(meterRegistry, "megalith.outbox.lock.misses");
        this.scans = counter(meterRegistry, "megalith.outbox.scans");
        this.emptyScans = counter(meterRegistry, "megalith.outbox.scans.empty");
        Gauge.builder("megalith.outbox.pending", store, target -> target.pendingCount(producer))
            .tag("producer", producer.name())
            .register(meterRegistry);
    }

    // Local hint only: the durable row and the shared publisher lock remain authoritative.
    @EventListener
    public void wake(OutboxProducer source) {
        if (source == producer) {
            signalled.set(true);
        }
    }

    @Scheduled(fixedDelayString = "${megalith.outbox.poll-interval:200}")
    public void publishReady() {
        poll(System.nanoTime());
    }

    void poll(long now) {
        if (!signalled.getAndSet(false) && now - nextScan < 0 && System.currentTimeMillis() < retryAt.get()) {
            return;
        }
        // Retry lock misses and errors on the next tick, not after the idle delay.
        nextScan = now;
        try {
            boolean acquired =
                taskLock.tryRun(
                    OutboxLockNames.publisher(producer.name()), () -> publishReadyUnderLock(now));
            if (!acquired) {
                lockMisses.increment();
            }
        } catch (RuntimeException e) {
            failures.increment();
            log.error("Outbox publishing cycle failed for {}", producer, e);
        }
    }

    private void publishReadyUnderLock(long now) {
        scans.increment();
        if (System.currentTimeMillis() >= retryAt.get()) {
            retryAt.set(Long.MAX_VALUE);
        }
        List<OutboxRecord> records = store.findReady(producer, batchSize);
        if (records.isEmpty()) {
            emptyScans.increment();
            // Bound recovery time for missed hints (including a crashed or rolling replica).
            idleMillis = Math.clamp(idleMillis * 2, 400L, 5000L);
            nextScan = now + TimeUnit.MILLISECONDS.toNanos(idleMillis);
            return;
        }
        idleMillis = 0;
        CompletableFuture.allOf(
                records.stream()
                    .map(
                        record ->
                            CompletableFuture.runAsync(() -> publishOne(record), publisherExecutor))
                    .toArray(CompletableFuture[]::new))
            .join();
    }

    private void publishOne(OutboxRecord record) {
        try {
            MessageProperties messageProperties = new MessageProperties();
            messageProperties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
            messageProperties.setContentEncoding(StandardCharsets.UTF_8.name());
            messageProperties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
            messageProperties.setMessageId(record.eventId());
            messageProperties.setHeader("eventType", record.eventType());
            Message message =
                new Message(record.payload().getBytes(StandardCharsets.UTF_8), messageProperties);
            CorrelationData correlationData = new CorrelationData(record.eventId());

            rabbitTemplate.send(exchangeFor(record.eventType()), "", message, correlationData);
            CorrelationData.Confirm confirm =
                correlationData
                    .getFuture()
                    .get(confirmTimeoutMillis, TimeUnit.MILLISECONDS);
            if (!confirm.ack()) {
                throw new IllegalStateException("broker nack: " + confirm.reason());
            }
            if (correlationData.getReturned() != null) {
                throw new IllegalStateException(
                    "unroutable message: " + correlationData.getReturned().getReplyText());
            }

            store.delete(record.id(), record.producer());
            published.increment();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            reschedule(record, e);
        } catch (Exception e) {
            reschedule(record, e);
        }
    }

    private void reschedule(OutboxRecord record, Exception failure) {
        failures.increment();
        int nextAttempt = record.attempts() + 1;
        long baseSeconds =
            switch (nextAttempt) {
                case 1 -> 1;
                case 2 -> 5;
                case 3 -> 30;
                case 4 -> 120;
                default -> 300;
            };
        double jitter = ThreadLocalRandom.current().nextDouble(0.8, 1.2);
        long delayMillis = (long) (baseSeconds * jitter * 1000);
        long due = System.currentTimeMillis() + delayMillis;
        store.reschedule(
            record.id(),
            record.producer(),
            LocalDateTime.now().plusNanos(TimeUnit.MILLISECONDS.toNanos(delayMillis)),
            failure.getMessage());
        retryAt.accumulateAndGet(due, Math::min);
        if (nextAttempt >= 20) {
            log.error(
                "Outbox event {} has failed {} times and will continue retrying",
                record.eventId(),
                nextAttempt,
                failure);
        } else {
            log.warn("Outbox event {} publish failed", record.eventId(), failure);
        }
    }

    private String exchangeFor(String eventType) {
        return eventExchanges.getOrDefault(eventType, defaultExchange);
    }

    private Counter counter(MeterRegistry registry, String name) {
        return Counter.builder(name)
            .tag("producer", producer.name())
            .register(registry);
    }

    @PreDestroy
    void close() {
        publisherExecutor.close();
    }
}
