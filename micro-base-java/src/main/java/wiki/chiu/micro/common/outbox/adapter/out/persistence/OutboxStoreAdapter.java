package wiki.chiu.micro.common.outbox.adapter.out.persistence;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import wiki.chiu.micro.common.outbox.adapter.out.persistence.convertor.OutboxPersistenceConvertor;
import wiki.chiu.micro.common.outbox.adapter.out.persistence.entity.OutboxEventEntity;
import wiki.chiu.micro.common.outbox.adapter.out.persistence.repository.OutboxEventRepository;
import wiki.chiu.micro.common.outbox.application.model.OutboxRecord;
import wiki.chiu.micro.common.outbox.application.model.OutboxStatus;
import wiki.chiu.micro.common.outbox.application.port.out.OutboxStore;
import wiki.chiu.micro.common.outbox.domain.OutboxProducer;

public class OutboxStoreAdapter implements OutboxStore {

    private final OutboxEventRepository repository;
    private final Consumer<OutboxProducer> wake;

    public OutboxStoreAdapter(OutboxEventRepository repository, Consumer<OutboxProducer> wake) {
        this.repository = repository;
        this.wake = wake;
    }

    @Override
    public void insert(
        String eventId,
        OutboxProducer producer,
        String aggregateType,
        String aggregateId,
        String eventType,
        String payload) {
        LocalDateTime now = LocalDateTime.now();
        OutboxEventEntity entity = OutboxPersistenceConvertor.toEntity(
            eventId, producer, aggregateType, aggregateId, eventType, payload, now);
        repository.save(entity);
        signalAfterCommit(producer);
    }

    private void signalAfterCommit(OutboxProducer producer) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            wake.accept(producer);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                wake.accept(producer);
            }
        });
    }

    @Override
    public List<OutboxRecord> findReady(OutboxProducer producer, int limit) {
        return repository.findReady(producer, LocalDateTime.now(), PageRequest.ofSize(limit)).stream()
            .map(OutboxPersistenceConvertor::toRecord)
            .toList();
    }

    @Override
    public boolean delete(long id, OutboxProducer producer) {
        return repository.deleteByIdAndProducer(id, producer) == 1;
    }

    @Override
    public void reschedule(
        long id, OutboxProducer producer, LocalDateTime availableAt, String error) {
        repository.reschedule(id, producer, availableAt, truncate(error));
    }

    @Override
    public long pendingCount(OutboxProducer producer) {
        return repository.countByProducerAndState(producer, "READY");
    }

    @Override
    public OutboxStatus status(OutboxProducer producer) {
        var counts = repository.counts(producer);
        return new OutboxStatus(producer, counts.getReady(), counts.getPaused(), counts.getMaximumAttempts());
    }

    @Override
    public boolean manage(String eventId, OutboxProducer producer, String action) {
        boolean changed = switch (action.toLowerCase(Locale.ROOT)) {
            case "pause" -> repository.pause(eventId, producer) == 1;
            case "resume", "retry" ->
                repository.resume(eventId, producer, LocalDateTime.now()) == 1;
            case "discard" -> repository.discard(eventId, producer) == 1;
            default -> throw new IllegalArgumentException("Unsupported outbox action: " + action);
        };
        if (changed) {
            signalAfterCommit(producer);
        }
        return changed;
    }

    private static String truncate(String error) {
        if (error == null) {
            return "unknown publish failure";
        }
        return error.length() <= 2000 ? error : error.substring(0, 2000);
    }
}
