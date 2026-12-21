package wiki.chiu.micro.user.adapter.in.messaging;

import com.rabbitmq.client.Channel;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import wiki.chiu.micro.common.constant.Const;
import wiki.chiu.micro.common.message.UserLoggedInMessage;
import wiki.chiu.micro.common.messaging.RetryingMessageRecoverer;
import wiki.chiu.micro.user.application.port.in.UserIdentityService;

@Component
public class UserLoggedInMessageListener {
    private final UserIdentityService identities;
    private final RetryingMessageRecoverer recoverer;

    public UserLoggedInMessageListener(
        UserIdentityService identities,
        @Qualifier("loginMessageRecoverer") RetryingMessageRecoverer recoverer) {
        this.identities = identities;
        this.recoverer = recoverer;
    }

    @RabbitListener(
        queues = Const.USER_LOGGED_IN_QUEUE,
        messageConverter = "jsonMessageConverter",
        executor = "mqExecutor")
    public void handle(UserLoggedInMessage event, Channel channel, Message message) {
        try {
            identities.recordLoginTime(event.userId(), UserMessageConvertor.loginTime(event));
            channel.basicAck(message.getMessageProperties().getDeliveryTag(), false);
        } catch (Exception failure) {
            recoverer.recover(message, channel, failure);
        }
    }
}
