package wiki.chiu.micro.user.adapter.in.http;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import wiki.chiu.micro.common.application.model.Page;
import wiki.chiu.micro.common.auth.web.AuthPrincipalCodec;
import wiki.chiu.micro.common.exception.MissException;
import wiki.chiu.micro.common.security.AuthPrincipal;
import wiki.chiu.micro.user.application.model.UserExport;
import wiki.chiu.micro.user.application.model.UserListing;
import wiki.chiu.micro.user.application.model.UserView;
import wiki.chiu.micro.user.domain.User;

class UserControllerTest extends UserRouteFixture {

    @Test
    void getRegisterPageReturnsToken() throws Exception {
        when(registrationService.issuePage("alice")).thenReturn("token-x");

        mockMvc
            .perform(get("/sys/user/auth/register/page").param("username", "alice"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").value("token-x"));
    }

    @Test
    void getRegisterPageMissingParamReturns400() throws Exception {
        mockMvc.perform(get("/sys/user/auth/register/page")).andExpect(status().isBadRequest());
    }

    @Test
    void checkRegisterPageReturnsBoolean() throws Exception {
        when(registrationService.isPageValid("tk")).thenReturn(true);

        mockMvc
            .perform(get("/sys/user/register/check").param("token", "tk"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").value(true));
    }

    @Test
    void imageUploadReturnsUrl() throws Exception {
        when(assetService.upload(anyString(), any())).thenReturn("https://oss/x.png");
        MockMultipartFile file = new MockMultipartFile("image", "x.png", "image/png", new byte[]{1});

        mockMvc
            .perform(multipart("/sys/user/register/image/upload").file(file).param("token", "tk"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").value("https://oss/x.png"));
    }

    @Test
    void imageUploadRejectsEmptyFile() throws Exception {
        MockMultipartFile file = new MockMultipartFile("image", "x.png", "image/png", new byte[0]);

        mockMvc
            .perform(multipart("/sys/user/register/image/upload").file(file).param("token", "tk"))
            .andExpect(status().isBadRequest());

        verify(assetService, never()).upload(anyString(), any());
    }

    @Test
    void imageDeleteReturnsSuccess() throws Exception {
        mockMvc
            .perform(
                delete("/sys/user/register/image/delete")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"url\":\"https://oss/x.png\",\"token\":\"tk\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200));
        verify(assetService).delete("tk", "https://oss/x.png");
    }

    @Test
    void downloadRendersTheUserExportAsAnAttachment() throws Exception {
        when(exportService.export())
            .thenReturn(
                new UserExport(
                    List.of(
                        new User(
                            1L, "alice", "nick", "avatar", "a@b.com", "138", "pwd", 1, null,
                            null, null, null))));

        mockMvc
            .perform(get("/sys/user/download"))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Disposition", "attachment; filename=users.sql"))
            .andExpect(content().string(containsString("INSERT INTO m_user")))
            .andExpect(content().string(containsString("'alice'")));
    }

    @Test
    void deleteReturnsSuccess() throws Exception {
        mockMvc
            .perform(post("/sys/user/delete").contentType(MediaType.APPLICATION_JSON).content("[1,2]"))
            .andExpect(status().isOk());
        verify(userService).deleteUsers(List.of(1L, 2L));
    }

    @Test
    void invalidUserBodyIsRejectedBeforeHandler() throws Exception {
        mockMvc
            .perform(post("/sys/user/save").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.msg").value("username must not be blank"));

        verify(userService, never()).saveOrUpdate(any());
    }

    @ParameterizedTest
    @CsvSource({"one,two,passwords do not match", "'   ','   ',password must not be blank"})
    void registrationRejectsInvalidPasswords(String password, String confirmation, String message)
        throws Exception {
        String body = """
            {"username":"alice","nickname":"Alice","password":"%s","confirmPassword":"%s",
             "email":"alice@example.com","token":"tk"}
            """.formatted(password, confirmation);

        mockMvc
            .perform(
                post("/sys/user/register/save").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.msg").value(message));

        verify(registrationService, never()).register(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\"password\":\"   \","})
    void newUserRequiresNonBlankPassword(String passwordField) throws Exception {
        String body = """
            {"username":"alice","nickname":"Alice","avatar":"https://example.com/avatar.png",
             %s"email":"alice@example.com","phone":"13800000000","status":1,"roles":["ROLE_USER"]}
            """.formatted(passwordField);

        mockMvc
            .perform(post("/sys/user/save").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.msg").value("password required when creating user"));

        verify(userService, never()).saveOrUpdate(any());
    }

    @Test
    void deleteRejectsNullAndNonPositiveIds() throws Exception {
        mockMvc
            .perform(
                post("/sys/user/delete").contentType(MediaType.APPLICATION_JSON).content("[null,0]"))
            .andExpect(status().isBadRequest());

        verify(userService, never()).deleteUsers(any());
    }

    @Test
    void pageRejectsNonPositivePage() throws Exception {
        mockMvc.perform(get("/sys/user/page/0").param("size", "5")).andExpect(status().isBadRequest());

        verify(userService, never()).listPage(anyInt(), anyInt());
    }

    @Test
    void onlyBundledPagesWithTheRoleGrantIncludeRoleOptions() throws Exception {
        Page<UserView> page = Page.zeroBasedResult(List.of(), 0, 1, 5);
        when(userService.listPage(1, 5)).thenReturn(page);
        when(userService.listWithRoles(1, 5)).thenReturn(new UserListing(page,
            List.of(new UserListing.RoleOption("editor", "Editor"))));
        String principal = AuthPrincipalCodec.encode(new AuthPrincipal(42L, List.of(), List.of(), "/sys/role/valid/all"));
        mockMvc.perform(get("/sys/user/page/1").param("bootstrap", "true"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.roles").doesNotExist());
        mockMvc.perform(get("/sys/user/page/1").header(AuthPrincipalCodec.HEADER_NAME, principal))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.empty").value(true));
        mockMvc.perform(get("/sys/user/page/1").header(AuthPrincipalCodec.HEADER_NAME, principal).param("bootstrap", "true"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.users.empty").value(true))
            .andExpect(jsonPath("$.data.roles[0].code").value("editor"))
            .andExpect(jsonPath("$.data.roles[0].name").value("Editor"));
    }

    @Test
    void pageReturnsPage() throws Exception {
        when(userService.listPage(anyInt(), anyInt())).thenReturn(Page.zeroBasedResult(List.of(), 0, 1, 5));

        mockMvc
            .perform(get("/sys/user/page/1").param("size", "5"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.pageNumber").value(0))
            .andExpect(jsonPath("$.data.pageSize").value(5))
            .andExpect(jsonPath("$.data.empty").value(true));
    }

    @Test
    void infoNotFoundReturns404() throws Exception {
        when(userService.findInfo(9L)).thenThrow(new MissException("not found"));
        assertMissing("/sys/user/info/9");
    }

    @ParameterizedTest
    @ValueSource(strings = {"user", "role", "menu", "authority"})
    void unknownPathReturns404(String resource) throws Exception {
        mockMvc.perform(get("/sys/{resource}/unknown", resource)).andExpect(status().isNotFound());
    }

    @Test
    void internalPasswordLockUsesPatch() throws Exception {
        mockMvc.perform(get("/inner/user/42/password-lock")).andExpect(status().isNotFound());
        mockMvc.perform(patch("/inner/user/42/password-lock")).andExpect(status().isOk());
        verify(identityService).lockAfterPasswordFailures(42L);
    }
}
