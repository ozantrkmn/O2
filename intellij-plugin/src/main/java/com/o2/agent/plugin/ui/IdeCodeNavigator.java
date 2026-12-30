package com.o2.agent.plugin.ui;

import com.intellij.navigation.ChooseByNameContributor;
import com.intellij.navigation.ChooseByNameContributorEx;
import com.intellij.navigation.ItemPresentation;
import com.intellij.navigation.NavigationItem;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.util.indexing.FindSymbolParameters;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Resolves clickable file, class, and function/method references using IntelliJ's native
 * Go-to-Symbol / Go-to-Class / Go-to-File indexes ({@link ChooseByNameContributor}),
 * with automatic fallback to {@link CodeReferenceNavigator} during dumb mode or for unindexed files.
 */
public final class IdeCodeNavigator {

    private record ScoredItem(NavigationItem item, int score, String label) {
    }

    private IdeCodeNavigator() {
    }

    public static void navigateAsync(
            Project project,
            Path projectRoot,
            String rawRef,
            List<String> cachedProjectFiles,
            Set<String> openEditorRelativePaths,
            String messageContextMarkdown,
            Consumer<String> onNavigated,
            Runnable onNotFound) {

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            CodeReferenceNavigator.ParsedRef parsed = CodeReferenceNavigator.parseReference(rawRef);
            Set<String> contextHints = CodeReferenceNavigator.extractContextHints(messageContextMarkdown);

            // 1. Direct file path (with optional line number)
            if (parsed.filePath() != null) {
                CodeReferenceNavigator.NavigationTarget fileTarget = CodeReferenceNavigator.resolve(
                        projectRoot, rawRef, cachedProjectFiles, openEditorRelativePaths, messageContextMarkdown);
                if (fileTarget != null) {
                    openPathTarget(project, fileTarget, onNavigated, onNotFound);
                    return;
                }
                // Fallback to IntelliJ's native FILE_EP_NAME index (handles huge repos / freshly created files)
                if (!DumbService.isDumb(project)) {
                    String baseName = extractFileName(parsed.filePath());
                    ScoredItem bestFile = findBestContributorItem(
                            project,
                            ChooseByNameContributor.FILE_EP_NAME.getExtensionList(),
                            baseName,
                            parsed,
                            contextHints,
                            openEditorRelativePaths,
                            false);
                    if (bestFile != null) {
                        navigateToItemWithOptionalLine(project, bestFile, parsed.lineNumber(), onNavigated, onNotFound);
                        return;
                    }
                }
                notifyNotFound(onNotFound);
                return;
            }

            // 2. IntelliJ native PSI index for classes, inner classes, methods, functions, and fields
            if (!DumbService.isDumb(project)) {
                ScoredItem best = resolveViaPsiIndex(project, parsed, contextHints, openEditorRelativePaths);
                if (best != null) {
                    navigateToItem(best, onNavigated, onNotFound);
                    return;
                }

                // If ClassName.memberName wasn't matched directly in SYMBOL_EP_NAME (e.g., inherited/nested or language quirk),
                // locate the class file via CLASS_EP_NAME and search inside it for the member line.
                if (parsed.className() != null && parsed.memberName() != null) {
                    ScoredItem classItem = findBestContributorItem(
                            project,
                            ChooseByNameContributor.CLASS_EP_NAME.getExtensionList(),
                            parsed.className(),
                            parsed,
                            contextHints,
                            openEditorRelativePaths,
                            false);
                    if (classItem != null) {
                        Path classFilePath = ReadAction.computeBlocking(() -> extractNioPath(classItem.item()));
                        if (classFilePath != null) {
                            int line = CodeReferenceNavigator.findMemberLineInFile(classFilePath, parsed.memberName());
                            if (line > 0) {
                                String label = classFilePath.getFileName().toString() + ":" + line;
                                openPathTarget(project, new CodeReferenceNavigator.NavigationTarget(classFilePath, line, label),
                                        onNavigated, onNotFound);
                                return;
                            }
                        }
                        navigateToItem(classItem, onNavigated, onNotFound);
                        return;
                    }
                }
            }

            // 3. Disk-based fallback (works during dumb mode / indexing / non-indexed languages)
            CodeReferenceNavigator.NavigationTarget diskTarget = CodeReferenceNavigator.resolve(
                    projectRoot, rawRef, cachedProjectFiles, openEditorRelativePaths, messageContextMarkdown);
            if (diskTarget != null) {
                openPathTarget(project, diskTarget, onNavigated, onNotFound);
                return;
            }

            notifyNotFound(onNotFound);
        });
    }

    private static ScoredItem resolveViaPsiIndex(
            Project project,
            CodeReferenceNavigator.ParsedRef parsed,
            Set<String> contextHints,
            Set<String> openEditorRelativePaths) {

        // Case A: Class + member, or standalone method/function
        if (parsed.memberName() != null) {
            ScoredItem match = findBestContributorItem(
                    project,
                    ChooseByNameContributor.SYMBOL_EP_NAME.getExtensionList(),
                    parsed.memberName(),
                    parsed,
                    contextHints,
                    openEditorRelativePaths,
                    false);
            if (match != null) {
                return match;
            }
            // Try libraries only if user explicitly qualified with a class name
            if (parsed.className() != null) {
                return findBestContributorItem(
                        project,
                        ChooseByNameContributor.SYMBOL_EP_NAME.getExtensionList(),
                        parsed.memberName(),
                        parsed,
                        contextHints,
                        openEditorRelativePaths,
                        true);
            }
            return null;
        }

        // Case B: Class / interface / record / enum / type
        if (parsed.className() != null) {
            ScoredItem match = findBestContributorItem(
                    project,
                    ChooseByNameContributor.CLASS_EP_NAME.getExtensionList(),
                    parsed.className(),
                    parsed,
                    contextHints,
                    openEditorRelativePaths,
                    false);
            if (match != null) {
                return match;
            }
            // Some languages (TS types, Go structs, etc.) register in SYMBOL_EP_NAME rather than CLASS_EP_NAME
            match = findBestContributorItem(
                    project,
                    ChooseByNameContributor.SYMBOL_EP_NAME.getExtensionList(),
                    parsed.className(),
                    parsed,
                    contextHints,
                    openEditorRelativePaths,
                    false);
            if (match != null) {
                return match;
            }
            return findBestContributorItem(
                    project,
                    ChooseByNameContributor.CLASS_EP_NAME.getExtensionList(),
                    parsed.className(),
                    parsed,
                    contextHints,
                    openEditorRelativePaths,
                    true);
        }

        return null;
    }

    private static ScoredItem findBestContributorItem(
            Project project,
            List<ChooseByNameContributor> contributors,
            String symbolName,
            CodeReferenceNavigator.ParsedRef parsed,
            Set<String> contextHints,
            Set<String> openEditorRelativePaths,
            boolean includeLibraries) {

        if (symbolName == null || symbolName.isBlank()) {
            return null;
        }

        return ReadAction.computeBlocking(() -> {
            List<NavigationItem> collected = new ArrayList<>();
            FindSymbolParameters params = FindSymbolParameters.simple(project, includeLibraries);

            for (ChooseByNameContributor contributor : contributors) {
                try {
                    if (contributor instanceof ChooseByNameContributorEx ex) {
                        ex.processElementsWithName(symbolName, item -> {
                            if (item != null && item.canNavigate()) {
                                collected.add(item);
                            }
                            return collected.size() < 80;
                        }, params);
                    } else {
                        NavigationItem[] items = contributor.getItemsByName(symbolName, symbolName, project, includeLibraries);
                        if (items != null) {
                            for (NavigationItem item : items) {
                                if (item != null && item.canNavigate()) {
                                    collected.add(item);
                                    if (collected.size() >= 80) {
                                        break;
                                    }
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            if (collected.isEmpty()) {
                return null;
            }

            ScoredItem best = null;
            for (NavigationItem item : collected) {
                int score = scoreNavigationItem(item, parsed, contextHints, openEditorRelativePaths);
                if (best == null || score > best.score()) {
                    best = new ScoredItem(item, score, buildDisplayLabel(item, symbolName));
                }
            }
            return best;
        });
    }

    private static int scoreNavigationItem(
            NavigationItem item,
            CodeReferenceNavigator.ParsedRef parsed,
            Set<String> contextHints,
            Set<String> openEditorRelativePaths) {

        int score = 0;
        ItemPresentation pres = item.getPresentation();
        String location = pres != null && pres.getLocationString() != null
                ? pres.getLocationString().toLowerCase(Locale.ROOT)
                : "";
        String presentable = pres != null && pres.getPresentableText() != null
                ? pres.getPresentableText().toLowerCase(Locale.ROOT)
                : "";

        String filePath = "";
        String fileName = "";
        if (item instanceof PsiElement psi) {
            PsiFile pf = psi.getContainingFile();
            if (pf != null) {
                fileName = pf.getName().toLowerCase(Locale.ROOT);
                VirtualFile vf = pf.getVirtualFile();
                if (vf != null) {
                    filePath = vf.getPath().replace('\\', '/').toLowerCase(Locale.ROOT);
                }
            }
        }

        // Exact file path suffix match (when looking up via FILE_EP_NAME)
        if (parsed.filePath() != null) {
            String targetPath = parsed.filePath().replace('\\', '/').toLowerCase(Locale.ROOT);
            if (filePath.endsWith("/" + targetPath) || filePath.equals(targetPath)) {
                score += 2000;
            }
        }

        // Match containing class / FQN when user clicked ClassName.methodName() or pkg.ClassName
        if (parsed.qualifiedClassName() != null) {
            String qcn = parsed.qualifiedClassName().toLowerCase(Locale.ROOT);
            String qcnSlash = qcn.replace('.', '/');
            if (location.contains(qcn) || filePath.contains(qcnSlash)) {
                score += 2500;
            }
        }
        if (parsed.className() != null) {
            String cls = parsed.className().toLowerCase(Locale.ROOT);
            boolean locMatch = containsIdentifier(location, cls);
            boolean fileMatch = fileName.startsWith(cls + ".") || filePath.contains("/" + cls + ".");
            if (locMatch && fileMatch) {
                score += 2200;
            } else if (locMatch || fileMatch) {
                score += 1800;
            }
        }

        // Boost symbols whose file or containing class was mentioned in the same chat message
        for (String hint : contextHints) {
            if (hint.length() < 3) {
                continue;
            }
            if ((!fileName.isEmpty() && (fileName.equals(hint) || fileName.startsWith(hint + ".")))
                    || (!filePath.isEmpty() && filePath.endsWith("/" + hint))
                    || (!location.isEmpty() && containsIdentifier(location, hint))) {
                score += 900;
                break;
            }
        }

        // Boost symbols in currently open editor tabs
        if (openEditorRelativePaths != null && !filePath.isEmpty()) {
            for (String openRel : openEditorRelativePaths) {
                String normOpen = openRel.replace('\\', '/').toLowerCase(Locale.ROOT);
                if (filePath.endsWith("/" + normOpen) || filePath.equals(normOpen)) {
                    score += 300;
                    break;
                }
            }
        }

        // When looking for a method/function, prefer items with parentheses in presentable text (methods over fields)
        if (parsed.memberName() != null && presentable.contains("(")) {
            score += 120;
        }

        // Slight preference for production sources over tests / jar libraries
        if (filePath.contains("/src/main/")) {
            score += 40;
        } else if (filePath.contains("/src/test/")) {
            score -= 10;
        } else if (filePath.contains(".jar!")) {
            score -= 200;
        }

        return score;
    }

    private static boolean containsIdentifier(String text, String id) {
        int idx = text.indexOf(id);
        while (idx >= 0) {
            boolean leftOk = idx == 0 || !Character.isJavaIdentifierPart(text.charAt(idx - 1));
            int end = idx + id.length();
            boolean rightOk = end == text.length() || !Character.isJavaIdentifierPart(text.charAt(end));
            if (leftOk && rightOk) {
                return true;
            }
            idx = text.indexOf(id, idx + 1);
        }
        return false;
    }

    private static String buildDisplayLabel(NavigationItem item, String fallbackName) {
        String name = item.getName() != null && !item.getName().isBlank() ? item.getName() : fallbackName;
        if (item instanceof PsiElement psi) {
            PsiFile pf = psi.getContainingFile();
            if (pf != null && !pf.getName().equalsIgnoreCase(name)) {
                return name + " (" + pf.getName() + ")";
            }
        }
        ItemPresentation pres = item.getPresentation();
        if (pres != null && pres.getLocationString() != null && !pres.getLocationString().isBlank()) {
            return name + " " + pres.getLocationString().trim();
        }
        return name;
    }

    private static Path extractNioPath(NavigationItem item) {
        if (item instanceof PsiElement psi) {
            PsiFile pf = psi.getContainingFile();
            if (pf != null && pf.getVirtualFile() != null && pf.getVirtualFile().isInLocalFileSystem()) {
                try {
                    return Path.of(pf.getVirtualFile().getPath());
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    private static void navigateToItem(
            ScoredItem scored,
            Consumer<String> onNavigated,
            Runnable onNotFound) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (scored.item().canNavigate()) {
                scored.item().navigate(true);
                if (onNavigated != null) {
                    onNavigated.accept(scored.label());
                }
            } else if (onNotFound != null) {
                onNotFound.run();
            }
        });
    }

    private static void navigateToItemWithOptionalLine(
            Project project,
            ScoredItem scored,
            int oneBasedLine,
            Consumer<String> onNavigated,
            Runnable onNotFound) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (oneBasedLine > 0 && scored.item() instanceof PsiElement psi) {
                PsiFile pf = psi.getContainingFile();
                if (pf != null && pf.getVirtualFile() != null) {
                    new OpenFileDescriptor(project, pf.getVirtualFile(), oneBasedLine - 1, 0).navigate(true);
                    if (onNavigated != null) {
                        onNavigated.accept(pf.getName() + ":" + oneBasedLine);
                    }
                    return;
                }
            }
            if (scored.item().canNavigate()) {
                scored.item().navigate(true);
                if (onNavigated != null) {
                    onNavigated.accept(scored.label());
                }
            } else if (onNotFound != null) {
                onNotFound.run();
            }
        });
    }

    private static void openPathTarget(
            Project project,
            CodeReferenceNavigator.NavigationTarget target,
            Consumer<String> onNavigated,
            Runnable onNotFound) {
        ApplicationManager.getApplication().invokeLater(() -> {
            VirtualFile vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target.file());
            if (vf != null) {
                int zeroBasedLine = Math.max(0, target.lineNumber() - 1);
                new OpenFileDescriptor(project, vf, zeroBasedLine, 0).navigate(true);
                if (onNavigated != null) {
                    onNavigated.accept(target.displayLabel());
                }
            } else if (onNotFound != null) {
                onNotFound.run();
            }
        });
    }

    private static void notifyNotFound(Runnable onNotFound) {
        if (onNotFound != null) {
            ApplicationManager.getApplication().invokeLater(onNotFound);
        }
    }

    private static String extractFileName(String path) {
        String norm = path.replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        return slash >= 0 ? norm.substring(slash + 1) : norm;
    }
}
