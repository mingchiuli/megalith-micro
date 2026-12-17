package wiki.chiu.micro.blog.adapter.out.http.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

import wiki.chiu.micro.common.security.InternalHttpHeaders;

class AuthHttpServiceContractTest {

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "encoded-principal")
    void websocketTicketSendsAnOptionalPrincipal(String principal) {
        var restClientBuilder =
            RestClient.builder()
                .baseUrl("https://auth.test")
                .configureMessageConverters(
                    converters -> converters.withJsonConverter(new JacksonJsonHttpMessageConverter()));
        var server = MockRestServiceServer.bindTo(restClientBuilder).build();
        var client =
            HttpServiceProxyFactory.builderFor(RestClientAdapter.create(restClientBuilder.build()))
                .build()
                .createClient(AuthHttpService.class);

        server
            .expect(requestTo("https://auth.test/token/websocket"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(principal == null
                ? headerDoesNotExist(InternalHttpHeaders.PRINCIPAL)
                : header(InternalHttpHeaders.PRINCIPAL, principal))
            .andExpect(content().json("{\"roomId\":\"blog-7\",\"expiresAt\":12345}"))
            .andRespond(
                withSuccess(
                    "{\"msg\":\"success\",\"code\":200,\"data\":\"ticket\"}",
                    MediaType.APPLICATION_JSON));

        assertThat(client.issueWebSocketTicket(new WebSocketTicketReq("blog-7", 12345L), principal).data())
            .isEqualTo("ticket");
        server.verify();
    }
}
