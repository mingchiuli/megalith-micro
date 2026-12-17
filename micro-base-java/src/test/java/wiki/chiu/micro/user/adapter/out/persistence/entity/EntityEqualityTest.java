package wiki.chiu.micro.user.adapter.out.persistence.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

class EntityEqualityTest {

    @Test
    void persistedEntitiesUseDatabaseIdentityRegardlessOfMutableFields() {
        var first = new AuthorityEntity(9L, "read", null, "http", "GET", "/read", 1L, null, null, 1, 0);
        var second = new AuthorityEntity(9L, "write", null, "http", "POST", "/write", 1L, null, null, 2, 0);

        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
    }

    @Test
    void transientEntitiesAreOnlyEqualToThemselvesAndHashIsStableAcrossMutation() {
        var first = new UserEntity();
        var second = new UserEntity();
        int hash = first.hashCode();

        first.setUsername("after");

        assertNotEquals(first, second);
        assertEquals(hash, first.hashCode());
    }
}
