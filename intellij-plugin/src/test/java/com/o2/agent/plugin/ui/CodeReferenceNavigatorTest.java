package com.o2.agent.plugin.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CodeReferenceNavigatorTest {

    @Test
    void resolvesFileWithLineRangeClassInnerClassMultiLineMethodsAndBareNames(@TempDir Path tempDir) throws Exception {
        Path svc = tempDir.resolve("src/main/java/com/demo/OrderService.java");
        Path ctrl = tempDir.resolve("src/main/java/com/demo/OrderController.java");
        Files.createDirectories(svc.getParent());
        Files.writeString(svc, """
                package com.demo;

                import java.util.Map;

                public class OrderService {
                    public static final class InnerHelper {
                        public void helperRun() {}
                    }

                    OrderService() {
                    }

                    Map<String, Object> buildOrderSummary(
                            String id,
                            boolean verbose) {
                        return Map.of();
                    }

                    public void processOrder(String id) {
                        System.out.println(id);
                    }
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(ctrl, """
                package com.demo;

                public class OrderController {
                    public void processOrder() {
                    }
                }
                """, StandardCharsets.UTF_8);

        List<String> files = List.of(
                "src/main/java/com/demo/OrderService.java",
                "src/main/java/com/demo/OrderController.java"
        );

        // File + line number
        var fileLine = CodeReferenceNavigator.resolve(tempDir, "OrderService.java:19", files, Set.of(), "");
        assertNotNull(fileLine);
        assertEquals(svc, fileLine.file());
        assertEquals(19, fileLine.lineNumber());

        // File + #L range
        var fileHashRange = CodeReferenceNavigator.resolve(tempDir, "src/main/java/com/demo/OrderService.java#L6-L8", files, Set.of(), "");
        assertNotNull(fileHashRange);
        assertEquals(svc, fileHashRange.file());
        assertEquals(6, fileHashRange.lineNumber());

        // Class + method with arguments
        var classMethod = CodeReferenceNavigator.resolve(tempDir, "OrderService.processOrder(String id)", files, Set.of(), "");
        assertNotNull(classMethod);
        assertEquals(svc, classMethod.file());
        assertEquals(19, classMethod.lineNumber());

        // Package-private multi-line method with generic return type containing spaces
        var multiLineMethod = CodeReferenceNavigator.resolve(tempDir, "OrderService.buildOrderSummary", files, Set.of(), "");
        assertNotNull(multiLineMethod);
        assertEquals(svc, multiLineMethod.file());
        assertEquals(13, multiLineMethod.lineNumber());

        // Standalone camelCase method name WITHOUT parentheses
        assertTrue(CodeReferenceNavigator.isNavigableCodeToken("buildOrderSummary"));
        var bareMethod = CodeReferenceNavigator.resolve(tempDir, "buildOrderSummary", files, Set.of(), "");
        assertNotNull(bareMethod);
        assertEquals(svc, bareMethod.file());
        assertEquals(13, bareMethod.lineNumber());

        // Inner class
        var innerClass = CodeReferenceNavigator.resolve(tempDir, "InnerHelper", files, Set.of(), "");
        assertNotNull(innerClass);
        assertEquals(svc, innerClass.file());
        assertEquals(6, innerClass.lineNumber());

        // Standalone method disambiguated by class name mentioned in the same chat message (even without .java)
        var ctxMethod = CodeReferenceNavigator.resolve(
                tempDir,
                "processOrder()",
                files,
                Set.of(),
                "Look at `OrderController` where `processOrder()` is defined.");
        assertNotNull(ctxMethod);
        assertEquals(ctrl, ctxMethod.file());
        assertEquals(4, ctxMethod.lineNumber());

        // Out-of-workspace absolute paths are rejected
        Path outside = Files.createTempFile("o2-outside", ".java");
        try {
            assertNull(CodeReferenceNavigator.resolve(tempDir, outside.toAbsolutePath().toString(), files, Set.of(), ""));
        } finally {
            Files.deleteIfExists(outside);
        }
    }
}
