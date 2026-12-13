package wiki.chiu.micro.user.adapter.in.http;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import wiki.chiu.micro.common.web.ValidatedRequest;
import wiki.chiu.micro.user.application.port.out.ServiceStore;
import wiki.chiu.micro.user.application.service.ServiceDirectoryImpl;
import wiki.chiu.micro.user.domain.RouteService;

class ServiceDirectoryControllerTest {

    private final ServiceStore store = mock(ServiceStore.class);
    private final ServiceDirectoryHttpHandler handler =
        new ServiceDirectoryHttpHandler(new ServiceDirectoryImpl(store), new ValidatedRequest());
    private final MockMvc mvc = MockMvcBuilders.routerFunctions(new UserRoutes().serviceRouter(handler)).build();

    @Test
    void listsCreatesUpdatesAndDeletesServices() throws Exception {
        var service = new RouteService(7L, "Example", "example.svc.chiu.wiki", 9000);
        when(store.findAll()).thenReturn(List.of(service));
        mvc.perform(get("/sys/service/list"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].id").value(7))
            .andExpect(jsonPath("$.data[0].host").value(service.host()));
        mvc.perform(post("/sys/service/save").contentType(MediaType.APPLICATION_JSON).content("""
            {"name":"Example","host":"example.svc.chiu.wiki","port":9001}
            """)).andExpect(status().isOk());
        verify(store).saveOrUpdate(new RouteService(null, "Example", service.host(), 9001));
        mvc.perform(post("/sys/service/save").contentType(MediaType.APPLICATION_JSON).content("""
            {"id":7,"name":"Example","host":"example.svc.chiu.wiki","port":9000}
            """)).andExpect(status().isOk());
        verify(store).saveOrUpdate(service);
        mvc.perform(post("/sys/service/delete/7")).andExpect(status().isOk());
        verify(store).deleteUnused(7L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"external.test", "example.svc.chiu.wiki/path", "gateway.svc.chiu.wiki",
        "db.infra.chiu.wiki", "example.svc.chiu.wiki.other.test"})
    void rejectsNonApplicationTargets(String host) throws Exception {
        mvc.perform(post("/sys/service/save").contentType(MediaType.APPLICATION_JSON).content("""
            {"name":"Bad","host":"%s","port":9000}
            """.formatted(host))).andExpect(status().isBadRequest());
        verifyNoInteractions(store);
    }

    @Test
    void rejectsInvalidPortAndId() throws Exception {
        mvc.perform(post("/sys/service/save").contentType(MediaType.APPLICATION_JSON).content("""
            {"name":"Example","host":"example.svc.chiu.wiki","port":65536}
            """)).andExpect(status().isBadRequest());
        mvc.perform(post("/sys/service/delete/0")).andExpect(status().isBadRequest());
        verifyNoInteractions(store);
    }
}
