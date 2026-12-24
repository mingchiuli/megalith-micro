package wiki.chiu.micro.user.application.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;

import wiki.chiu.micro.common.exception.BaseException;
import wiki.chiu.micro.user.application.model.MenuDraft;
import wiki.chiu.micro.user.application.model.MenuPreparation;
import wiki.chiu.micro.user.application.port.out.MenuReader;
import wiki.chiu.micro.user.application.port.out.MenuWriter;

class MenuServiceImplTest {
    private final MenuReader menus = mock(MenuReader.class);
    private final MenuWriter writer = mock(MenuWriter.class);
    private final MenuServiceImpl service = new MenuServiceImpl(menus, writer);
    private final MenuPreparation snapshot = new MenuPreparation(List.of(
        new MenuPreparation.Node(3, 0, 0), new MenuPreparation.Node(4, 3, 0),
        new MenuPreparation.Node(5, 4, 1), new MenuPreparation.Node(6, 0, 1)),
        List.of(7L, 8L), List.of("admin", "reader"));

    @Test
    void deleteRejectsMenuWithChildrenBeforeTheWrapperTransaction() {
        when(menus.prepare()).thenReturn(snapshot);

        BaseException exception = assertThrows(BaseException.class, () -> service.delete(3L));

        assertEquals("先删除子菜单，不允许直接删除父菜单", exception.getMessage());
        verifyNoInteractions(writer);
    }

    @Test
    void deletePreparesRoleMetadataBeforeTheWrapperTransaction() {
        when(menus.prepare()).thenReturn(snapshot);
        service.delete(5L);
        verify(writer).deleteMenu(5L, List.of(7L, 8L), List.of("admin", "reader"));
    }

    @Test
    void hidingUsesOnlyDescendantsAndCannotReparentIntoItsOwnSubtree() {
        when(menus.prepare()).thenReturn(snapshot);
        var invalid = new MenuDraft(3L, 4L, "title", "root", "", "", "", 1, 0, 1);
        assertThrows(BaseException.class, () -> service.saveOrUpdate(invalid));
        verifyNoInteractions(writer);
        var hide = new MenuDraft(3L, 0L, "title", "root", "", "", "", 1, 0, 1);
        service.saveOrUpdate(hide);
        verify(writer).saveMenu(UserModelConvertor.toMenu(hide), List.of(4L, 5L),
            snapshot.roleIds(), snapshot.roleCodes());
    }
}
