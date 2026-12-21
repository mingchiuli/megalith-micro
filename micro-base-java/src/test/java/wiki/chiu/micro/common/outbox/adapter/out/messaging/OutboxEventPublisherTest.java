package wiki.chiu.micro.common.outbox.adapter.out.messaging;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import wiki.chiu.micro.common.outbox.application.model.OutboxRecord;
import wiki.chiu.micro.common.outbox.application.port.out.OutboxStore;
import wiki.chiu.micro.common.outbox.config.OutboxProperties;
import wiki.chiu.micro.common.outbox.domain.OutboxProducer;
import wiki.chiu.micro.common.scheduling.RedisTaskLock;
import wiki.chiu.micro.common.scheduling.config.TaskLockProperties;

class OutboxEventPublisherTest {

    private final OutboxStore store = mock(OutboxStore.class);
    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final RedissonClient redisson = mock(RedissonClient.class);
    private final OutboxProperties properties = new OutboxProperties();
    private OutboxEventPublisher publisher;

    @BeforeEach
    void setUp() {
        properties.setExchanges(Map.of(OutboxProducer.BLOG, "blog.exchange"));
        properties.setPublisherConcurrency(1);
        properties.setConfirmTimeoutMillis(100);
        RLock lock = mock(RLock.class);
        when(redisson.getLock("megalith:default:task:outbox:publisher:BLOG")).thenReturn(lock);
        when(lock.tryLock()).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);
        publisher = newPublisher();
    }

    @AfterEach
    void tearDown() {
        publisher.close();
    }

    @Test
    void idleTicksSkipTheDatabaseButCommitAndRecoveryScansStillDrainWork() {
        publisher.poll(0);
        publisher.wake(OutboxProducer.USER);
        publisher.poll(200_000_000L);
        verify(store).findReady(OutboxProducer.BLOG, 50);
        publisher.wake(OutboxProducer.BLOG);
        publisher.poll(210_000_000L);
        verify(store, times(2)).findReady(OutboxProducer.BLOG, 50);
        publisher.poll(6_000_000_000L);
        verify(store, times(3)).findReady(OutboxProducer.BLOG, 50);
    }

    @Test
    void confirmedMessageIsPhysicallyDeleted() {
        OutboxRecord record = record();
        when(store.findReady(OutboxProducer.BLOG, 50)).thenReturn(List.of(record));
        completeConfirm(true, null);

        publisher.publishReady();

        verify(store).delete(record.id(), OutboxProducer.BLOG);
        verify(store, never())
            .reschedule(
                eq(record.id()),
                eq(OutboxProducer.BLOG),
                any(LocalDateTime.class),
                any(String.class));
    }

    @Test
    void brokerNackSchedulesAutomaticRetryWithoutDeleting() {
        OutboxRecord record = record();
        when(store.findReady(OutboxProducer.BLOG, 50)).thenReturn(List.of(record));
        completeConfirm(false, "broker unavailable");

        publisher.publishReady();

        verify(store, never()).delete(record.id(), OutboxProducer.BLOG);
        verify(store)
            .reschedule(
                eq(record.id()),
                eq(OutboxProducer.BLOG),
                any(LocalDateTime.class),
                eq("broker nack: broker unavailable"));
    }

    @Test
    void eventTypeCanUseADedicatedExchange() {
        publisher.close();
        properties.setEventExchanges(Map.of("UserDeletedMessage", "user.deleted.exchange"));
        publisher = newPublisher();
        OutboxRecord record =
            new OutboxRecord(
                2L,
                "event-2",
                OutboxProducer.BLOG,
                "USER_DELETION",
                "42",
                "UserDeletedMessage",
                "{}",
                0,
                LocalDateTime.now());
        when(store.findReady(OutboxProducer.BLOG, 50)).thenReturn(List.of(record));
        completeConfirm("user.deleted.exchange", true, null);

        publisher.publishReady();

        verify(store).delete(record.id(), OutboxProducer.BLOG);
    }

    private OutboxEventPublisher newPublisher() {
        return new OutboxEventPublisher(
            store,
            rabbitTemplate,
            new RedisTaskLock(redisson, new TaskLockProperties()),
            OutboxProducer.BLOG,
            properties.getBatchSize(),
            properties.getPublisherConcurrency(),
            properties.getConfirmTimeoutMillis(),
            properties.defaultExchange(OutboxProducer.BLOG),
            properties.getEventExchanges(),
            new SimpleMeterRegistry());
    }

    private void completeConfirm(boolean ack, String reason) {
        completeConfirm("blog.exchange", ack, reason);
    }

    private void completeConfirm(String exchange, boolean ack, String reason) {
        doAnswer(
                invocation -> {
                    CorrelationData correlation = invocation.getArgument(3);
                    correlation.getFuture().complete(new CorrelationData.Confirm(ack, reason));
                    return null;
                })
            .when(rabbitTemplate)
            .send(eq(exchange), eq(""), any(Message.class), any(CorrelationData.class));
    }

    private OutboxRecord record() {
        return new OutboxRecord(
            1L,
            "event-1",
            OutboxProducer.BLOG,
            "BLOG",
            "42",
            "BlogChangedMessage",
            "{}",
            0,
            LocalDateTime.now());
    }
}
