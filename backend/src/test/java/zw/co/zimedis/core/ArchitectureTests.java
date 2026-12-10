package zw.co.zimedis.core;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ArchitectureTests {
    @Test
    void modulesHaveNoCyclesOrIllegalInternalAccess() {
        ApplicationModules.of(ZimedisApplication.class).verify();
    }
}
