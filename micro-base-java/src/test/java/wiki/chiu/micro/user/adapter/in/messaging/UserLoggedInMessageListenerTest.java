package wiki.chiu.micro.user.adapter.in.messaging;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.rabbitmq.client.Channel;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;

import wiki.chiu.micro.common.message.UserLoggedInMessage;
import wiki.chiu.micro.common.messaging.RetryingMessageRecoverer;
import wiki.chiu.micro.user.application.port.in.UserIdentityService;

class UserLoggedInMessageListenerTest {
    private final UserIdentityService identities = mock(UserIdentityService.class);
    private final RetryingMessageRecoverer recoverer = mock(RetryingMessageRecoverer.class);
    private final UserLoggedInMessageListener listener = new UserLoggedInMessageListener(identities, recoverer);
    private final Channel channel = mock(Channel.class);
    private final Message message = MessageBuilder.withBody(new byte[0]).setDeliveryTag(12L).build();
    private final UserLoggedInMessage event = new UserLoggedInMessage("event-1", 7L, "SMS", 1_800_000_000_123L);
    private final LocalDateTime time =
        Instant.ofEpochMilli(event.occurredAt()).atZone(ZoneId.systemDefault()).toLocalDateTime();

    @Test
    void recordsAuthenticationTimeBeforeAcknowledging() throws Exception {
        listener.handle(event, channel, message);

        var order = inOrder(identities, channel);
        order.verify(identities).recordLoginTime(7L, time);
        order.verify(channel).basicAck(12L, false);
        verifyNoInteractions(recoverer);
    }

    @Test
    void aFailedCommitLeavesAcknowledgementToTheRetryHandler() {
        var failure = new IllegalStateException("commit failed");
        doThrow(failure).when(identities).recordLoginTime(7L, time);

        listener.handle(event, channel, message);

        verify(recoverer).recover(message, channel, failure);
        verifyNoInteractions(channel);
    }
}
