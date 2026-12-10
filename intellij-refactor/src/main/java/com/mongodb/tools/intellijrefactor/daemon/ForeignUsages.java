package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiPolyVariantReference;
import com.intellij.psi.PsiReference;
import com.intellij.psi.ResolveResult;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiClassOwner;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.PsiSearchHelper;
import com.intellij.psi.search.UsageSearchContext;
import com.intellij.psi.search.searches.ClassInheritorsSearch;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.psi.util.InheritanceUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.usageView.UsageInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// The usages of a member that live outside Java files (Groovy, Kotlin, ...).
final class ForeignUsages {

    private static final Set<String> SOURCE_EXTENSIONS = Set.of("groovy", "gvy", "gy", "gsh", "kt", "scala", "sc");

    private static final int MAX_REPORTED = 8;

    private ForeignUsages() {
    }

    static void refuseIfAny(final Project project, final String what, final Collection<? extends PsiElement> elements) {
        List<String> found = new ArrayList<>();
        ReadAction.run(() -> {
            for (PsiReference reference : foreignReferences(project, elements)) {
                PsiElement usage = reference.getElement();
                if (OpModes.groovyInfo() && isGroovy(usage.getContainingFile())) {
                    recordUnverified(project, usage.getContainingFile(), usage,
                            usage.getTextRange().getStartOffset() + reference.getRangeInElement().getStartOffset());
                    continue;
                }
                found.add(describe(project, usage.getContainingFile(), usage) + ": " + usage.getText() + " ("
                        + usage.getContainingFile().getLanguage().getDisplayName() + ")");
            }
        });
        if (!found.isEmpty()) {
            throw new DaemonException("REFACTORING_FAILED", what + " is used outside Java, where the op would not rewrite the usage "
                    + "and the compile gate would not check it: " + String.join("; ", found));
        }
        refuseUnresolvedMentions(project, what, elements);
    }

    // For inline_parameter under non-java=ide-rewrite: the Groovy/Kotlin usages of method are calls whose argument at
    // index the Change Signature that ends the op drops (the Groovy plugin's GrChangeSignatureUsageProcessor, as in
    // remove_parameter), which keeps behaviour only when it is what the parameter was inlined to: the same constant as
    // the Java callers' (constant), or a Spock wildcard (_) that matches any argument.
    static void guardInlinedParameter(final Project project, final String what, final PsiMethod method, final int index,
            final PsiExpression constant) {
        if (!OpModes.nonJavaIdeRewrite()) {
            return;
        }
        List<String> refused = new ArrayList<>();
        ReadAction.run(() -> {
            String constantText = constant == null ? null : constant.getText().trim();
            for (PsiReference reference : foreignReferences(project, List.of(method))) {
                PsiElement element = reference.getElement();
                String where = describe(project, element.getContainingFile(), element) + ": ";
                PsiElement call = element.getParent();
                // Under groovy-unverified=info a Groovy usage the Change Signature does not leave verified is info, not
                // a refusal.
                boolean info = OpModes.groovyInfo() && isGroovy(element.getContainingFile());
                int offset = element.getTextRange().getStartOffset() + reference.getRangeInElement().getStartOffset();
                if (constantText == null) {
                    if (info) {
                        recordUnverified(project, element.getContainingFile(), element, offset);
                        continue;
                    }
                    refused.add(where + (call == null ? element : call).getText() + " (the Java callers pass an expression, not a constant)");
                    continue;
                }
                Object[] arguments = groovyArguments(call);
                if (arguments == null) {
                    if (info) {
                        recordUnverified(project, element.getContainingFile(), element, offset);
                        continue;
                    }
                    refused.add(where + (call == null ? element : call).getText() + " (not a call, so its argument is not dropped)");
                    continue;
                }
                if (index >= arguments.length) {
                    if (info) {
                        recordUnverified(project, element.getContainingFile(), element, offset);
                        continue;
                    }
                    refused.add(where + call.getText() + " (passes no argument at position " + (index + 1) + ")");
                    continue;
                }
                String argument = ((PsiElement) arguments[index]).getText().trim();
                if (!"_".equals(argument) && !sameConstant(argument, constantText)) {
                    if (info) {
                        recordUnverified(project, element.getContainingFile(), element, offset);
                        continue;
                    }
                    refused.add(where + call.getText() + " (passes " + argument + " where every Java call passes " + constantText + ")");
                }
            }
        });
        if (!refused.isEmpty()) {
            throw new DaemonException("REFACTORING_FAILED", what + ": a usage outside Java would lose an argument that is not the inlined "
                    + "value (only the same constant, or a Spock wildcard '_', is dropped without changing what it checks): "
                    + String.join("; ", refused));
        }
        refuseUnresolvedMentions(project, what, List.of(method));
    }

    // The expression arguments of a Groovy call (GrCall) with no named or closure arguments, or null when it is not one.
    private static Object[] groovyArguments(final PsiElement call) {
        if (call == null || !call.getClass().getName().startsWith("org.jetbrains.plugins.groovy.")) {
            return null;
        }
        try {
            Object[] named = (Object[]) call.getClass().getMethod("getNamedArguments").invoke(call);
            Object[] closures = (Object[]) call.getClass().getMethod("getClosureArguments").invoke(call);
            if (named.length > 0 || closures.length > 0) {
                return null;
            }
            return (Object[]) call.getClass().getMethod("getExpressionArguments").invoke(call);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static boolean sameConstant(final String groovy, final String java) {
        return groovy.equals(java) || isQuoted(groovy) && isQuoted(java)
                && groovy.substring(1, groovy.length() - 1).equals(java.substring(1, java.length() - 1))
                && groovy.indexOf('$') < 0 && groovy.indexOf('\\') < 0;
    }

    private static boolean isQuoted(final String text) {
        return text.length() >= 2 && (text.charAt(0) == '\'' || text.charAt(0) == '"') && text.charAt(text.length() - 1) == text.charAt(0);
    }

    // For an op that lets IntelliJ rewrite the usages: refuses the unresolved mentions of elements (non-java=ide-
    // rewrite); under non-java=refuse every resolved usage instead.
    static void guardRewrite(final Project project, final String what, final Collection<? extends PsiElement> elements) {
        if (OpModes.nonJavaIdeRewrite()) {
            refuseUnresolvedMentions(project, what, elements);
        } else {
            refuseIfAny(project, what, elements);
        }
    }

    // The usages outside Java of elements that the usages found by a processor (usages) do not cover: refused with
    // IntelliJ's own finding, a usage it reports but would not rewrite.
    static void requireCoveredByUsages(final Project project, final String what, final Collection<? extends PsiElement> elements,
            final UsageInfo[] usages) {
        if (!OpModes.nonJavaIdeRewrite()) {
            return;
        }
        List<String> uncovered = new ArrayList<>();
        ReadAction.run(() -> {
            for (PsiReference reference : foreignReferences(project, elements)) {
                PsiElement element = reference.getElement();
                PsiElement call = element.getParent() != null ? element.getParent() : element;
                boolean covered = false;
                for (UsageInfo usage : usages) {
                    PsiElement usageElement = usage.getElement();
                    if (usageElement != null && usageElement.getContainingFile() == element.getContainingFile()
                            && (call.getTextRange().intersects(usageElement.getTextRange())
                            || element.getTextRange().intersects(usageElement.getTextRange()))) {
                        covered = true;
                        break;
                    }
                }
                if (!covered && OpModes.groovyInfo() && isGroovy(element.getContainingFile())) {
                    recordUnverified(project, element.getContainingFile(), element, element.getTextRange().getStartOffset()
                            + reference.getRangeInElement().getStartOffset());
                } else if (!covered) {
                    uncovered.add(describe(project, element.getContainingFile(), element) + ": " + call.getText() + " ("
                            + element.getContainingFile().getLanguage().getDisplayName() + ")");
                }
            }
        });
        if (!uncovered.isEmpty()) {
            throw new DaemonException("REFACTORING_FAILED", what + ": IntelliJ finds these usages outside Java but has no rewrite for them "
                    + "(and the compile gate would not check them): " + String.join("; ", uncovered));
        }
    }

    // The mentions of the identifier of elements in non-Java source files that IntelliJ resolves to no reference to them
    // and to no other member (see the class comment).
    static void refuseUnresolvedMentions(final Project project, final String what, final Collection<? extends PsiElement> elements) {
        if (!OpModes.nonJavaIdeRewrite()) {
            return;
        }
        Set<String> found = new java.util.LinkedHashSet<>();
        Set<String> gate = new java.util.LinkedHashSet<>();
        ReadAction.run(() -> {
            GlobalSearchScope scope = GlobalSearchScope.projectScope(project);
            Map<String, Reach> reaches = new java.util.LinkedHashMap<>();
            Set<String> resolved = new HashSet<>();
            for (PsiReference reference : foreignReferences(project, elements)) {
                resolved.add(key(reference.getElement().getContainingFile(),
                        reference.getElement().getTextRange().getStartOffset() + reference.getRangeInElement().getStartOffset()));
            }
            for (PsiElement element : elements) {
                boolean constructor = element instanceof PsiMethod && ((PsiMethod) element).isConstructor();
                String name = identifier(element);
                if (name == null || name.isEmpty()) {
                    continue;
                }
                reaches.computeIfAbsent(name + (constructor ? "(" : ""), k -> new Reach(name, constructor)).add(element, scope);
            }
            for (Reach reach : reaches.values()) {
                PsiSearchHelper.getInstance(project).processElementsWithWord((occurrence, offsetInElement) -> {
                    PsiFile file = occurrence.getContainingFile();
                    if (file == null || file instanceof PsiJavaFile || !isNonJavaSource(file) || !languageOf(file).equals("groovy")) {
                        return true;
                    }
                    int offset = occurrence.getTextRange().getStartOffset() + offsetInElement;
                    if (resolved.contains(key(file, offset))) {
                        return true;
                    }
                    if (reach.constructor && !followedByParenthesis(file, offset + reach.name.length())) {
                        return true;
                    }
                    if (resolvesToAnotherMember(file, offset, elements)) {
                        return true;
                    }
                    if (reach.members && qualifierCannotBeTheDeclaringType(file, offset, reach)) {
                        return true;
                    }
                    if (inCode(file, offset) && reach.reaches(file)) {
                        if (OpModes.groovyInfo()) {
                            PsiElement leaf = file.findElementAt(offset);
                            recordUnverified(project, file, leaf == null ? file : leaf, offset);
                        } else {
                            found.add(describeAt(project, file, offset) + ": " + lineAt(file, offset));
                        }
                    }
                    return found.size() < 4 * MAX_REPORTED;
                }, scope, reach.name, (short) (UsageSearchContext.IN_CODE | UsageSearchContext.IN_FOREIGN_LANGUAGES
                        | UsageSearchContext.IN_PLAIN_TEXT), true);
                gateStaticallyCompiledMentions(project, scope, reach, resolved, gate);
            }
        });
        if (!found.isEmpty()) {
            List<String> all = new ArrayList<>(found);
            List<String> shown = all.size() > MAX_REPORTED ? all.subList(0, MAX_REPORTED) : all;
            throw new DaemonException("REFACTORING_FAILED", what + " is mentioned in Groovy code that could reach it (a file of its package, "
                    + "or one naming its class or a subtype) where IntelliJ resolves no reference to it, so no processor would rewrite "
                    + "it and the compile gate would not check it (a dynamic call?): "
                    + String.join("; ", shown) + (found.size() > shown.size() ? "; and more" : "")
                    + ". Type the Groovy usage by hand, or rename this member first");
        }
        if (!gate.isEmpty()) {
            OpExecutor.log("non-java mentions of " + what + " in Kotlin/Scala (the compile gate compiles their projects): " + gate);
            synchronized (GATE_FILES) {
                GATE_FILES.addAll(gate);
            }
        }
    }

    // Kotlin and Scala are compiled statically: a file that mentions the identifier is a compile risk, not a refusal.
    private static void gateStaticallyCompiledMentions(final Project project, final GlobalSearchScope scope, final Reach reach,
            final Set<String> resolved, final Set<String> gate) {
        Pattern word = Pattern.compile("(?<![\\p{L}\\p{N}_$])" + Pattern.quote(reach.name) + "(?![\\p{L}\\p{N}_$])"
                + (reach.constructor ? "(?=\\s*\\()" : ""));
        for (Path file : staticallyCompiledFiles(project)) {
            String text;
            try {
                text = Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
            } catch (IOException | RuntimeException e) {
                continue;
            }
            Matcher matcher = word.matcher(text);
            while (matcher.find()) {
                if (!resolved.contains(file.toString() + ":" + matcher.start())) {
                    gate.add(file.toString());
                    break;
                }
            }
        }
    }

    static void refuseScalaDeclarations(final PsiMethod method) {
        if (method.hasModifierProperty(PsiModifier.PRIVATE) || method.hasModifierProperty(PsiModifier.STATIC)
                || method.hasModifierProperty(PsiModifier.FINAL) || method.isConstructor()
                || method.getContainingClass() == null || method.getContainingClass().hasModifierProperty(PsiModifier.FINAL)) {
            return;
        }
        java.util.Set<String> typeNames = new java.util.HashSet<>();
        typeNames.add(method.getContainingClass().getName());
        for (com.intellij.psi.PsiClass inheritor : com.intellij.psi.search.searches.ClassInheritorsSearch.search(method.getContainingClass(),
                com.intellij.psi.search.GlobalSearchScope.allScope(method.getProject()), true).findAll()) {
            if (inheritor.getName() != null) {
                typeNames.add(inheritor.getName());
            }
        }
        for (Path file : staticallyCompiledFiles(method.getProject())) {
            String name = file.getFileName().toString();
            if (!name.endsWith(".scala") && !name.endsWith(".sc")) {
                continue;
            }
            String text;
            try {
                text = Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
            } catch (IOException | RuntimeException e) {
                continue;
            }
            List<Integer> defs = ScalaTemplates.overridingDefs(text, method.getName(), typeNames);
            if (!defs.isEmpty()) {
                int line = 1 + (int) text.substring(0, defs.get(0)).chars().filter(c -> c == '\n').count();
                throw new DaemonException("REFACTORING_FAILED", "a Scala file declares 'def " + method.getName() + "' ("
                        + diskPath(method.getProject(), file) + ":" + line + ") in a type that extends "
                        + method.getContainingClass().getName() + " or a subtype, which may override '" + method.getName()
                        + "'; IntelliJ has no Scala support to tell or to delete it: delete or rename that Scala method first");
            }
        }
    }

    // Every Kotlin and Scala file under the content roots, from the disk (not the VFS, which is refreshed only for the
    // source roots, and which a Kotlin-only directory need not be), skipping build output and VCS directories.
    private static List<Path> staticallyCompiledFiles(final Project project) {
        List<Path> files = new ArrayList<>();
        for (VirtualFile root : ProjectRootManager.getInstance(project).getContentRoots()) {
            Path base = root.toNioPath();
            try (java.util.stream.Stream<Path> walk = Files.walk(base)) {
                walk.filter(path -> {
                    for (Path part : base.relativize(path)) {
                        if (SKIPPED_DIRECTORIES.contains(part.toString())) {
                            return false;
                        }
                    }
                    String name = path.getFileName().toString();
                    return STATIC_EXTENSIONS.stream().anyMatch(extension -> name.endsWith("." + extension)) && Files.isRegularFile(path);
                }).sorted().forEach(files::add);
            } catch (IOException e) {
                throw new DaemonException("REFACTORING_FAILED", "cannot scan " + root + " for Kotlin and Scala files: " + e);
            }
        }
        return files;
    }

    // Groovy usages recorded since the last takeUnverified: with groovy-unverified=info a Groovy usage that IntelliJ
    // cannot resolve, or that an op does not rewrite, does not refuse the op (Groovy is test code only, and a broken
    // call fails when the tests run).
    private static final java.util.Map<String, String[]> UNVERIFIED = new java.util.LinkedHashMap<>();

    // kind of a Groovy Spock interaction (N * x.m(...), x.m(...) >> v), which can break silently.
    static final String KIND_SPOCK = "spock-interaction";
    static final String KIND_CALL = "call";
    static final String KIND_REFERENCE = "reference";

    private static final Pattern SPOCK_CARDINALITY = Pattern.compile("(?:^|[\\s({;])(?:\\d+|_|\\(\\s*\\d*\\s*\\.\\.\\s*(?:\\d+|_)\\s*\\))\\s*\\*\\s*$");
    private static final Pattern SPOCK_RESPONSE = Pattern.compile("^\\s*>>>?(?!=)");

    static boolean isGroovy(final PsiFile file) {
        return file != null && !(file instanceof PsiJavaFile) && file.getVirtualFile() != null && isNonJavaSource(file)
                && languageOf(file).equals("groovy");
    }

    // The usages collected since the last call, as {absolute file, line, kind} sorted by file, line, kind; emptied.
    static List<String[]> takeUnverified() {
        synchronized (UNVERIFIED) {
            List<String[]> list = new ArrayList<>(UNVERIFIED.values());
            UNVERIFIED.clear();
            list.sort((a, b) -> {
                int byFile = a[0].compareTo(b[0]);
                if (byFile != 0) {
                    return byFile;
                }
                int byLine = Integer.compare(Integer.parseInt(a[1]), Integer.parseInt(b[1]));
                return byLine != 0 ? byLine : a[2].compareTo(b[2]);
            });
            return list;
        }
    }

    private static void recordUnverified(final Project project, final PsiFile file, final PsiElement anchor, final int offset) {
        Document document = PsiDocumentManager.getInstance(project).getDocument(file);
        CharSequence text = file.getViewProvider().getContents();
        PsiElement extent = anchor;
        PsiElement leaf = file.findElementAt(offset);
        if (leaf != null) {
            extent = leaf.getParent() == null ? leaf : leaf.getParent();
            while (extent.getParent() != null && isCallLike(extent.getParent())
                    && extent.getParent().getTextRange().getStartOffset() == extent.getTextRange().getStartOffset()) {
                extent = extent.getParent();
            }
        }
        int start = extent.getTextRange().getStartOffset();
        int end = extent.getTextRange().getEndOffset();
        int lineStart = start;
        while (lineStart > 0 && text.charAt(lineStart - 1) != '\n') {
            lineStart--;
        }
        int lineEnd = end;
        while (lineEnd < text.length() && text.charAt(lineEnd) != '\n') {
            lineEnd++;
        }
        String kind;
        if (SPOCK_CARDINALITY.matcher(text.subSequence(lineStart, start)).find()
                || SPOCK_RESPONSE.matcher(text.subSequence(end, lineEnd)).find()) {
            kind = KIND_SPOCK;
        } else {
            String extentText = text.subSequence(start, end).toString();
            kind = extentText.indexOf('(') >= 0 && !extentText.contains(".&") ? KIND_CALL : KIND_REFERENCE;
        }
        int line = document == null ? 0 : document.getLineNumber(offset) + 1;
        String path = file.getVirtualFile().getPath();
        synchronized (UNVERIFIED) {
            UNVERIFIED.putIfAbsent(path + ":" + line + ":" + kind, new String[] {path, Integer.toString(line), kind});
        }
        OpExecutor.log("unverified Groovy usage (info, the op goes ahead): " + path + ":" + line + " " + kind);
    }

    // The usages without the Groovy "possible usages" (the Groovy plugin's GrMethodCallUsageInfo.isPossibleUsage: a
    // dynamic call it cannot tie to the method, which the editor offers in its preview and which makes
    // GrChangeSignatureUsageProcessor.shouldPreviewUsages true, so that a processor run without a preview does nothing
    // at all).
    static UsageInfo[] withoutPossibleGroovyUsages(final UsageInfo[] usages) {
        List<UsageInfo> kept = new ArrayList<>();
        for (UsageInfo usage : usages) {
            if (!isPossibleGroovyUsage(usage)) {
                kept.add(usage);
            }
        }
        return kept.toArray(UsageInfo.EMPTY_ARRAY);
    }

    private static boolean isPossibleGroovyUsage(final UsageInfo usage) {
        if (!usage.getClass().getName().equals("org.jetbrains.plugins.groovy.refactoring.changeSignature.GrMethodCallUsageInfo")) {
            return false;
        }
        try {
            return (Boolean) usage.getClass().getMethod("isPossibleUsage").invoke(usage);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private static boolean isCallLike(final PsiElement element) {
        String type = element.getClass().getSimpleName();
        return element.getClass().getName().startsWith("org.jetbrains.plugins.groovy.")
                && (type.contains("Call") || type.contains("ReferenceExpression") || type.contains("NewExpression"));
    }

    private static final Set<String> SKIPPED_DIRECTORIES = Set.of(".git", ".gradle", ".kotlin", "build", "out");

    private static final List<String> STATIC_EXTENSIONS = List.of("kt", "scala", "sc");

    // The files (absolute paths) whose Gradle projects the compile gate must compile in addition to the changed files:
    // Kotlin and Scala files that mention a member an op changed, which IntelliJ neither resolved nor rewrote.
    private static final Set<String> GATE_FILES = new java.util.LinkedHashSet<>();

    // The files collected since the last call (see GATE_FILES), emptying the collection.
    static List<String> takeGateFiles() {
        synchronized (GATE_FILES) {
            List<String> files = new ArrayList<>(GATE_FILES);
            GATE_FILES.clear();
            return files;
        }
    }

    // What a Groovy file must have to reach a member by name: the member's package, or its class or a subtype named.
    private static final class Reach {
        final String name;
        final boolean constructor;
        private final Set<String> packages = new HashSet<>();
        private final Set<String> importPackages = new HashSet<>();
        private final Set<String> classNames = new HashSet<>();
        private final List<PsiClass> declaringClasses = new ArrayList<>();
        // Whether every element is a method (not a constructor) or a field, whose mention can be qualified.
        boolean members = true;

        Reach(final String name, final boolean constructor) {
            this.name = name;
            this.constructor = constructor;
        }

        void add(final PsiElement element, final GlobalSearchScope scope) {
            PsiClass declaring = element instanceof PsiClass ? (PsiClass) element
                    : element instanceof PsiMember ? ((PsiMember) element).getContainingClass() : null;
            if (declaring == null) {
                return;
            }
            declaringClasses.add(declaring);
            if (element instanceof PsiClass || element instanceof PsiMethod && ((PsiMethod) element).isConstructor()) {
                members = false;
            }
            addClass(declaring, true);
            for (PsiClass subtype : ClassInheritorsSearch.search(declaring, scope, true).findAll()) {
                addClass(subtype, false);
            }
        }

        private void addClass(final PsiClass cls, final boolean declaring) {
            if (cls.getName() != null) {
                classNames.add(cls.getName());
            }
            PsiFile file = cls.getContainingFile();
            if (file instanceof PsiClassOwner) {
                String packageName = ((PsiClassOwner) file).getPackageName();
                importPackages.add(packageName);
                if (declaring) {
                    packages.add(packageName);
                }
            }
        }

        boolean reaches(final PsiFile file) {
            if (file instanceof PsiClassOwner && packages.contains(((PsiClassOwner) file).getPackageName())) {
                return true;
            }
            CharSequence text = file.getViewProvider().getContents();
            Matcher words = IDENTIFIER.matcher(text);
            while (words.find()) {
                if (classNames.contains(words.group())) {
                    return true;
                }
            }
            Matcher imports = WILDCARD_IMPORT.matcher(text);
            while (imports.find()) {
                if (importPackages.contains(imports.group(1))) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final Pattern IDENTIFIER = Pattern.compile("[\\p{L}_$][\\p{L}\\p{N}_$]*");
    private static final Pattern WILDCARD_IMPORT = Pattern.compile("(?m)^\\s*import\\s+(?:static\\s+)?([\\w.]+)\\.\\*");

    // Whether the mention at offset is code that can refer to a member: not a comment, not inside a string or GString
    // (Spock's def 'should aggregate'()), and not the name a declaration introduces (a local def aggregate = ..., a
    // method or parameter of that name).
    private static boolean inCode(final PsiFile file, final int offset) {
        PsiElement leaf = file.findElementAt(offset);
        if (leaf == null) {
            return true;
        }
        if (PsiTreeUtil.getParentOfType(leaf, PsiComment.class, false) != null) {
            return false;
        }
        for (PsiElement current = leaf; current != null && !(current instanceof PsiFile); current = current.getParent()) {
            String type = current.getClass().getSimpleName();
            if (type.contains("Literal") || type.contains("GString") || type.contains("GrString") || type.contains("StringTemplate")) {
                return false;
            }
        }
        if (leaf.getNode() != null && leaf.getNode().getElementType().toString().toLowerCase(java.util.Locale.ROOT).contains("string")) {
            return false;
        }
        // The identifier that is a direct child of a named declaration (a method, variable, field, class) is its name; a
        // reference expression, which is what a use is, is not a named element.
        PsiElement parent = leaf.getParent();
        return !(parent instanceof PsiNamedElement && !(parent instanceof PsiReference));
    }

    private static String languageOf(final PsiFile file) {
        String extension = file.getVirtualFile().getExtension().toLowerCase(java.util.Locale.ROOT);
        return extension.equals("kt") ? "kotlin" : extension.equals("scala") || extension.equals("sc") ? "scala" : "groovy";
    }

    private static List<PsiReference> foreignReferences(final Project project, final Collection<? extends PsiElement> elements) {
        List<PsiReference> result = new ArrayList<>();
        GlobalSearchScope scope = GlobalSearchScope.projectScope(project);
        for (PsiElement element : elements) {
            for (PsiReference reference : ReferencesSearch.search(element, scope, false).findAll()) {
                PsiFile file = reference.getElement().getContainingFile();
                if (file != null && !(file instanceof PsiJavaFile)) {
                    result.add(reference);
                }
            }
        }
        return result;
    }

    // Whether the mention at offset is a reference (or the call around it) that IntelliJ resolves to a method or
    // variable (a local, a parameter, a field, a property) that is not one of targets: another overload or an unrelated
    // member of the same name, which this op does not touch.
    private static boolean resolvesToAnotherMember(final PsiFile file, final int offset, final Collection<? extends PsiElement> targets) {
        PsiElement leaf = file.findElementAt(offset);
        PsiElement current = leaf;
        for (int depth = 0; current != null && !(current instanceof PsiFile) && depth < 4; depth++, current = current.getParent()) {
            PsiMethod called = resolvedCall(current);
            if (called != null && !targets.contains(called)) {
                return true;
            }
            for (PsiReference reference : current.getReferences()) {
                int start = current.getTextRange().getStartOffset() + reference.getRangeInElement().getStartOffset();
                int end = current.getTextRange().getStartOffset() + reference.getRangeInElement().getEndOffset();
                if (!(start <= offset && offset < end)) {
                    continue;
                }
                List<PsiElement> resolvedTo = new ArrayList<>();
                if (reference instanceof PsiPolyVariantReference) {
                    for (ResolveResult result : ((PsiPolyVariantReference) reference).multiResolve(false)) {
                        if (result.isValidResult() && result.getElement() != null) {
                            resolvedTo.add(result.getElement());
                        }
                    }
                } else if (reference.resolve() != null) {
                    resolvedTo.add(reference.resolve());
                }
                for (PsiElement target : resolvedTo) {
                    if ((target instanceof PsiMethod || target instanceof PsiVariable) && !targets.contains(target)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // Whether the mention at offset is qualified (q.name) by an expression whose type Groovy knows and that is neither
    // one of the declaring classes nor related to one by inheritance: the call cannot reach the member, even dynamically
    // (a String is never a CollectionInfoRetriever).
    private static boolean qualifierCannotBeTheDeclaringType(final PsiFile file, final int offset, final Reach reach) {
        PsiElement leaf = file.findElementAt(offset);
        PsiElement reference = leaf == null ? null : leaf.getParent();
        if (reference == null || !reference.getClass().getName().startsWith("org.jetbrains.plugins.groovy.")) {
            return false;
        }
        try {
            Object qualifier = reference.getClass().getMethod("getQualifierExpression").invoke(reference);
            if (qualifier == null) {
                return false;
            }
            Object type = qualifier.getClass().getMethod("getType").invoke(qualifier);
            PsiClass qualifierClass = type instanceof PsiClassType ? ((PsiClassType) type).resolve() : null;
            if (qualifierClass == null || CommonClassNames.JAVA_LANG_OBJECT.equals(qualifierClass.getQualifiedName())) {
                return false;
            }
            for (PsiClass declaring : reach.declaringClasses) {
                if (InheritanceUtil.isInheritorOrSelf(qualifierClass, declaring, true)
                        || InheritanceUtil.isInheritorOrSelf(declaring, qualifierClass, true)) {
                    return false;
                }
            }
            return !reach.declaringClasses.isEmpty();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    // The method a Groovy call expression (GrCall.resolveMethod(): a call, a new) resolves to, or null.
    private static PsiMethod resolvedCall(final PsiElement element) {
        if (!element.getClass().getName().startsWith("org.jetbrains.plugins.groovy.")) {
            return null;
        }
        try {
            Object result = element.getClass().getMethod("resolveMethod").invoke(element);
            return result instanceof PsiMethod ? (PsiMethod) result : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    // The name a mention would carry: a constructor's is its class's.
    private static String identifier(final PsiElement element) {
        if (element instanceof PsiMethod && ((PsiMethod) element).isConstructor()) {
            PsiClass containing = ((PsiMethod) element).getContainingClass();
            return containing == null ? null : containing.getName();
        }
        if (element instanceof PsiMethod || element instanceof PsiField || element instanceof PsiClass) {
            return ((PsiNamedElement) element).getName();
        }
        return null;
    }

    private static boolean isNonJavaSource(final PsiFile file) {
        VirtualFile virtualFile = file.getVirtualFile();
        return virtualFile != null && virtualFile.getExtension() != null
                && SOURCE_EXTENSIONS.contains(virtualFile.getExtension().toLowerCase(java.util.Locale.ROOT));
    }

    private static boolean followedByParenthesis(final PsiFile file, final int from) {
        CharSequence text = file.getViewProvider().getContents();
        int i = from;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i < text.length() && text.charAt(i) == '(';
    }

    private static String key(final PsiFile file, final int offset) {
        return file.getVirtualFile().getPath() + ":" + offset;
    }

    private static String lineAt(final PsiFile file, final int offset) {
        CharSequence text = file.getViewProvider().getContents();
        int start = offset;
        while (start > 0 && text.charAt(start - 1) != '\n') {
            start--;
        }
        int end = offset;
        while (end < text.length() && text.charAt(end) != '\n') {
            end++;
        }
        return text.subSequence(start, end).toString().trim();
    }

    private static String describeAt(final Project project, final PsiFile file, final int offset) {
        Document document = PsiDocumentManager.getInstance(project).getDocument(file);
        String line = document == null ? "?" : Integer.toString(document.getLineNumber(offset) + 1);
        return pathOf(project, file) + ":" + line;
    }

    private static String describe(final Project project, final PsiFile file, final PsiElement usage) {
        return describeAt(project, file, usage.getTextRange().getStartOffset());
    }

    private static String diskPath(final Project project, final Path file) {
        for (VirtualFile root : ProjectRootManager.getInstance(project).getContentRoots()) {
            Path base = root.toNioPath();
            if (file.startsWith(base)) {
                return base.relativize(file).toString();
            }
        }
        return file.toString();
    }

    private static String pathOf(final Project project, final PsiFile file) {
        VirtualFile virtualFile = file.getVirtualFile();
        VirtualFile root = virtualFile == null ? null : ProjectFileIndex.getInstance(project).getContentRootForFile(virtualFile);
        String relative = root == null ? null : VfsUtilCore.getRelativePath(virtualFile, root);
        return relative != null ? relative : virtualFile == null ? file.getName() : virtualFile.getPath();
    }
}
