package wiki.chiu.micro.user.adapter.in.http;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

import wiki.chiu.micro.common.auth.web.AuthPrincipalCodec;
import wiki.chiu.micro.common.exception.MissException;
import wiki.chiu.micro.common.security.AuthPrincipal;
import wiki.chiu.micro.user.application.model.AuthorityDraft;
import wiki.chiu.micro.user.application.model.AuthorityExport;
import wiki.chiu.micro.user.application.model.ResolvedAuthority;
import wiki.chiu.micro.user.domain.Authority;
import wiki.chiu.micro.user.domain.RouteService;

class AuthorityControllerTest extends UserRouteFixture {

    @Test
    void serviceDirectoryRequiresItsOwnGrant() throws Exception {
        when(authorityService.findAll()).thenReturn(List.of());
        when(authorityService.listWithServices()).thenReturn(new AuthorityExport(
            List.of(new RouteService(1L, "Base", "base.test", 8080)), List.of(), List.of()));
        String principal = AuthPrincipalCodec.encode(new AuthPrincipal(42L, List.of(), List.of(), "/sys/service/list"));
        mockMvc.perform(get("/sys/authority/list").param("bootstrap", "true"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").isArray());
        mockMvc.perform(get("/sys/authority/list").header(AuthPrincipalCodec.HEADER_NAME, principal).param("bootstrap", "true"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.authorities").isArray())
            .andExpect(jsonPath("$.data.services[0].host").value("base.test"));
    }

    @Test
    void listReturnsList() throws Exception {
        when(authorityService.findAll())
            .thenReturn(
                List.of(
                    new Authority(
                        1L, "READ", null, "HTTP", null, null, 5L, null, null, null, null)));

        mockMvc
            .perform(get("/sys/authority/list"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].code").value("READ"))
            .andExpect(jsonPath("$.data[0].protocol").value("HTTP"))
            .andExpect(jsonPath("$.data[0].serviceId").value(5))
            .andExpect(jsonPath("$.data[0].serviceHost").doesNotExist())
            .andExpect(jsonPath("$.data[0].prototype").doesNotExist());
    }

    @Test
    void internalRoutesKeepResolvedHttpAndWebSocketTargets() throws Exception {
        var service = new RouteService(5L, "example", "example.test", 8082);
        var http = new Authority(1L, "READ", "", "http", "GET", "/read", 5L, null, null, 1, 0);
        var ws = new Authority(2L, "ROOM", "", "ws", "GET", "/rooms/*", 5L, null, null, 1, 0);
        when(authorityService.findAllByService()).thenReturn(List.of(
            new ResolvedAuthority(http, service), new ResolvedAuthority(ws, service)));
        mockMvc
            .perform(get("/inner/authority/list"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].serviceHost").value("example.test"))
            .andExpect(jsonPath("$.data[0].servicePort").value(8082))
            .andExpect(jsonPath("$.data[1].protocol").value("ws"))
            .andExpect(jsonPath("$.data[1].serviceHost").value("example.test"))
            .andExpect(jsonPath("$.data[1].serviceId").doesNotExist());
    }

    @Test
    void infoReturnsAuthority() throws Exception {
        Authority vo = new Authority(1L, "READ", null, null, null, null, 5L, null, null, null, null);
        when(authorityService.findById(1L)).thenReturn(vo);

        mockMvc
            .perform(get("/sys/authority/info/1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.code").value("READ"));
    }

    @Test
    void infoNotFoundReturns404() throws Exception {
        when(authorityService.findById(9L)).thenThrow(new MissException("not found"));
        assertMissing("/sys/authority/info/9");
    }

    @Test
    void deleteReturnsSuccess() throws Exception {
        mockMvc
            .perform(
                post("/sys/authority/delete").contentType(MediaType.APPLICATION_JSON).content("[1,2]"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200));
        verify(authorityService).deleteAuthorities(List.of(1L, 2L));
    }

    @Test
    void savesOnlyTheServiceReference() throws Exception {
        mockMvc.perform(post("/sys/authority/save").contentType(MediaType.APPLICATION_JSON).content("""
            {"code":"ROOM","remark":"Room","protocol":"ws","methodType":"GET",
             "routePattern":"/rooms/*","serviceId":5,"type":1,"status":0}
            """)).andExpect(status().isOk());
        verify(authorityService).saveOrUpdate(
            new AuthorityDraft(null, "ROOM", "Room", "ws", "GET", "/rooms/*", 5L, 1, 0));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "\"routePattern\":\"/read\",\"serviceHost\":\"localhost\",\"servicePort\":8082",
        "\"routePattern\":\"/api/**/detail\",\"serviceId\":5"
    })
    void saveRejectsLegacyTargetOrInvalidWildcard(String target) throws Exception {
        String body = """
            {"code":"READ","remark":"read","protocol":"http","methodType":"GET",
             "type":0,"status":1,%s}
            """.formatted(target);

        mockMvc
            .perform(post("/sys/authority/save").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest());

        verify(authorityService, never()).saveOrUpdate(any());
    }

    @Test
    void downloadRendersTheAuthorityExport() throws Exception {
        when(authorityService.export())
            .thenReturn(
                new AuthorityExport(
                    List.of(new RouteService(5L, "example", "example.test", 8082)),
                    List.of(
                        new Authority(
                            6L,
                            "code",
                            "remark",
                            "proto",
                            "GET",
                            "/inner/x",
                            5L,
                            null,
                            null,
                            2,
                            1)),
                    List.of()));

        mockMvc
            .perform(get("/sys/authority/download"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("INSERT INTO m_service")))
            .andExpect(content().string(containsString("INSERT INTO m_authority")))
            .andExpect(content().string(containsString("'/inner/x'")));
    }
}
