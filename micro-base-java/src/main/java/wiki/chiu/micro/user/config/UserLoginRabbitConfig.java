package wiki.chiu.micro.user.config;

import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.FanoutExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import wiki.chiu.micro.common.constant.Const;
import wiki.chiu.micro.common.messaging.RetryTopology;
import wiki.chiu.micro.common.messaging.RetryingMessageRecoverer;

@Configuration(proxyBeanMethods = false)
public class UserLoginRabbitConfig {
    @Bean
    Declarables loginTopology() {
        var exchange = new FanoutExchange(Const.USER_LOGGED_IN_FANOUT_EXCHANGE, true, false);
        var queue = new Queue(Const.USER_LOGGED_IN_QUEUE, true, false, false);
        return new Declarables(exchange, queue, BindingBuilder.bind(queue).to(exchange));
    }

    @Bean
    Declarables loginRetryTopology() {
        return RetryTopology.forQueue(Const.USER_LOGGED_IN_QUEUE);
    }

    @Bean
    RetryingMessageRecoverer loginMessageRecoverer(@Qualifier("rabbitTemplate") RabbitTemplate rabbitTemplate) {
        return new RetryingMessageRecoverer(rabbitTemplate, Const.USER_LOGGED_IN_QUEUE);
    }
}
