package wiki.chiu.micro.user.adapter.in.http;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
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
import org.springframework.http.MediaType;

import wiki.chiu.micro.common.error.ExceptionMessage;
import wiki.chiu.micro.common.exception.BaseException;
import wiki.chiu.micro.common.exception.MissException;
import wiki.chiu.micro.user.application.model.MenuExport;
import wiki.chiu.micro.user.application.model.MenuNode;
import wiki.chiu.micro.user.domain.Menu;

class MenuControllerTest extends UserRouteFixture {

    @Test
    void infoReturnsMenu() throws Exception {
        Menu vo =
            new Menu(1L, null, "title", "name", null, null, null, null, null, null, null, null);
        when(menuService.findById(1L)).thenReturn(vo);

        mockMvc
            .perform(get("/sys/menu/info/1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.title").value("title"));
    }

    @Test
    void infoNotFoundReturns404() throws Exception {
        when(menuService.findById(9L)).thenThrow(new MissException("not found"));
        assertMissing("/sys/menu/info/9");
    }

    @Test
    void listReturnsTree() throws Exception {
        Menu menu =
            new Menu(1L, 0L, "root", "root", "/root", "RootView", 0, "icon", 1, 0, null, null);
        when(menuService.tree()).thenReturn(List.of(new MenuNode(menu, List.of())));

        mockMvc
            .perform(get("/sys/menu/list"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].id").value(1))
            .andExpect(jsonPath("$.data[0].title").value("root"))
            .andExpect(jsonPath("$.data[0].menu").doesNotExist())
            .andExpect(jsonPath("$.data[0].children").isArray());
    }

    @Test
    void downloadRendersTheMenuExport() throws Exception {
        when(menuService.export())
            .thenReturn(
                new MenuExport(
                    List.of(
                        new Menu(
                            4L, 0L, "title", "menu", "/url", "comp", 1, "icon", 9, 1, null,
                            null)),
                    List.of()));

        mockMvc
            .perform(get("/sys/menu/download"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("INSERT INTO m_menu")))
            .andExpect(content().string(containsString("'/url'")));
    }

    @Test
    void saveAuthorityReturnsSuccess() throws Exception {
        mockMvc
            .perform(
                post("/sys/menu/authority/3").contentType(MediaType.APPLICATION_JSON).content("[1,2]"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void getAuthoritiesInfoReturnsList() throws Exception {
        when(menuAuthorityService.getAuthoritiesInfo(any())).thenReturn(List.of());

        mockMvc
            .perform(get("/sys/menu/authority/3"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    void deletingParentBeforeChildrenReturns409() throws Exception {
        doThrow(new BaseException(ExceptionMessage.MENU_INVALID_OPERATE)).when(menuService).delete(3L);

        mockMvc
            .perform(post("/sys/menu/delete/3"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(45));

        verify(menuService).delete(3L);
    }

    @Test
    void invalidMenuBodyIsRejectedBeforeHandler() throws Exception {
        mockMvc
            .perform(post("/sys/menu/save").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.msg").value("parentId must not be null"));

        verify(menuService, never()).saveOrUpdate(any());
    }
}
