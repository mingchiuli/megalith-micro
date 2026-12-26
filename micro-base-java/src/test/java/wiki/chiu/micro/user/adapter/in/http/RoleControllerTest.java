package wiki.chiu.micro.user.adapter.in.http;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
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

import wiki.chiu.micro.common.application.model.Page;
import wiki.chiu.micro.common.enums.DataPermissionEnum;
import wiki.chiu.micro.common.exception.MissException;
import wiki.chiu.micro.user.application.model.RoleExport;
import wiki.chiu.micro.user.application.model.RoleView;
import wiki.chiu.micro.user.domain.Role;

class RoleControllerTest extends UserRouteFixture {

    @Test
    void infoReturnsRole() throws Exception {
        RoleView vo =
            new RoleView(
                new Role(1L, "admin", "ADMIN", null, null, null, null), List.of());
        when(roleService.info(1L)).thenReturn(vo);

        mockMvc
            .perform(get("/sys/role/info/1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.name").value("admin"));
    }

    @Test
    void infoNotFoundReturns404() throws Exception {
        when(roleService.info(9L)).thenThrow(new MissException("not found"));
        assertMissing("/sys/role/info/9");
    }

    @Test
    void getPageReturnsPage() throws Exception {
        when(roleService.getPage(1, 5)).thenReturn(Page.zeroBasedResult(List.of(), 0, 1, 5));

        mockMvc
            .perform(get("/sys/role/roles"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.pageNumber").value(0))
            .andExpect(jsonPath("$.data.pageSize").value(5))
            .andExpect(jsonPath("$.data.empty").value(true));
    }

    @Test
    void deleteReturnsSuccess() throws Exception {
        mockMvc
            .perform(post("/sys/role/delete").contentType(MediaType.APPLICATION_JSON).content("[1,2]"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200));
        verify(roleService).delete(List.of(1L, 2L));
    }

    @Test
    void invalidStatusIsRejectedBeforeHandler() throws Exception {
        mockMvc
            .perform(
                post("/sys/role/save")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"id\":null,\"name\":\"admin\",\"code\":\"ADMIN\","
                            + "\"remark\":\"\",\"status\":9}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.msg").value("status must be between 0 and 1"));

        verify(roleService, never()).saveOrUpdate(any());
    }

    @Test
    void saveRoleReturnsSuccess() throws Exception {
        mockMvc
            .perform(
                post("/sys/role/save")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"id\":null,\"name\":\"editor\",\"code\":\"editor\","
                            + "\"remark\":\"edit blogs\",\"status\":0}"))
            .andExpect(status().isOk());

        verify(roleService).saveOrUpdate(any());
    }

    @Test
    void saveMenuReturnsSuccess() throws Exception {
        mockMvc
            .perform(
                post("/sys/role/menu/3").contentType(MediaType.APPLICATION_JSON).content("[10,11]"))
            .andExpect(status().isOk());
        verify(roleMenuService).saveMenu(3L, List.of(10L, 11L));
    }

    @Test
    void saveMenuRejectsNonPositiveId() throws Exception {
        mockMvc
            .perform(post("/sys/role/menu/3").contentType(MediaType.APPLICATION_JSON).content("[0]"))
            .andExpect(status().isBadRequest());

        verify(roleMenuService, never()).saveMenu(anyLong(), any());
    }

    @Test
    void getMenusInfoReturnsList() throws Exception {
        when(roleMenuService.getMenusInfo(3L)).thenReturn(List.of());

        mockMvc
            .perform(get("/sys/role/menu/3"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    void saveDataPermissionsReturnsSuccess() throws Exception {
        mockMvc
            .perform(
                post("/sys/role/data-permission/3")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("[\"BLOG_VIEW_ALL\",\"BLOG_EDIT_ALL\"]"))
            .andExpect(status().isOk());

        verify(roleDataPermissionService)
            .saveDataPermissions(
                3L, List.of(DataPermissionEnum.BLOG_VIEW_ALL, DataPermissionEnum.BLOG_EDIT_ALL));
    }

    @Test
    void saveDataPermissionsAcceptsEmptyList() throws Exception {
        mockMvc
            .perform(
                post("/sys/role/data-permission/3")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("[]"))
            .andExpect(status().isOk());

        verify(roleDataPermissionService).saveDataPermissions(3L, List.of());
    }

    @Test
    void saveDataPermissionsRejectsNullElements() throws Exception {
        mockMvc
            .perform(
                post("/sys/role/data-permission/3")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("[null]"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.msg").value("dataPermissions must not contain null"));

        verify(roleDataPermissionService, never()).saveDataPermissions(anyLong(), any());
    }

    @Test
    void getDataPermissionsReturnsList() throws Exception {
        when(roleDataPermissionService.getDataPermissions(3L))
            .thenReturn(List.of(DataPermissionEnum.BLOG_VIEW_ALL));

        mockMvc
            .perform(get("/sys/role/data-permission/3"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0]").value("BLOG_VIEW_ALL"));
    }

    @Test
    void downloadRendersTheRoleExport() throws Exception {
        when(roleService.export())
            .thenReturn(
                new RoleExport(
                    List.of(new Role(2L, "admin", "ADMIN", null, null, null, 1)),
                    List.of(),
                    List.of()));

        mockMvc
            .perform(get("/sys/role/download"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("INSERT INTO m_role")))
            .andExpect(content().string(containsString("'ADMIN'")));
    }

    @Test
    void getValidAllReturnsList() throws Exception {
        when(roleService.getValidAll())
            .thenReturn(List.of(new Role(1L, "admin", "ADMIN", null, null, null, 0)));

        mockMvc
            .perform(get("/sys/role/valid/all"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].code").value("ADMIN"));
    }
}
