package me.skerik.justlogs.listener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Set;
import org.junit.jupiter.api.Test;

class CommandListenerTest {
    @Test
    void redactionCoversNamespacesCaseAndNonSpaceSeparators() {
        assertEquals("/cp ***", CommandListener.sanitize("/JustLogin:CP\told new", Set.of()));
        assertEquals("/unregister ***", CommandListener.sanitize("unregister secret", Set.of()));
        assertEquals("/captcha ***", CommandListener.sanitize("/captcha 12345", Set.of()));
        assertEquals("/justlogin ***", CommandListener.sanitize("/justlogin changepassword player secret", Set.of()));
        assertEquals("/tell ***", CommandListener.sanitize("minecraft:tell player private message", Set.of()));
        assertEquals("/msg ***", CommandListener.sanitize("/msg player private message", Set.of()));
        assertEquals("/login", CommandListener.sanitize("/login", Set.of()));
    }

    @Test
    void bareBlacklistLabelsMatchAllNamespacesAndQualifiedLabelsMatchOnlyTheirNamespace() {
        assertNull(CommandListener.sanitize("/plugin:spawn nowhere", Set.of("spawn")));
        assertNull(CommandListener.sanitize("/PLUGIN:Spawn nowhere", Set.of("plugin:spawn")));
        assertEquals("/other:spawn nowhere", CommandListener.sanitize("/other:spawn nowhere", Set.of("plugin:spawn")));
        assertEquals("/say hello", CommandListener.sanitize("say hello", Set.of()));
        assertNull(CommandListener.sanitize("/  ", Set.of()));
    }
}
