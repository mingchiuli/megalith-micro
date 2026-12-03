package wiki.chiu.micro.blog.adapter.in.http.contract;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.web.service.annotation.PostExchange;

class BlogHttpServiceContractTest {

    @Test
    void viewMutationHasAnExplicitResourcePath() throws NoSuchMethodException {
        var method = BlogHttpService.class.getMethod("setReadCount", Long.class);

        assertThat(method.getAnnotation(PostExchange.class).value()).isEqualTo("/blog/{blogId}/views");
    }
}
