package dev.controllermap;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.psi.*;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.PsiSearchHelper;
import com.intellij.ui.content.ContentManager;
import com.intellij.util.concurrency.AppExecutorUtil;

import javax.swing.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class MapToolWindow implements ToolWindowFactory {
    @Override public void createToolWindowContent(Project project, ToolWindow window) {
        ContentManager cm = window.getContentManager();
        View view = new View(project);
        var content = cm.getFactory().createContent(view.panel, "", false);
        content.setDisposer(view);
        cm.addContent(content);
        view.reload();
    }

    private static final class View implements Disposable, SpringReader.Links {
        private static final Logger LOG = Logger.getInstance(MapToolWindow.class);
        private final Project project;
        private final ProjectBrowser panel;
        private final SpringReader reader = new SpringReader(this);
        private volatile boolean disposed;
        private volatile int revision;

        View(Project project) {
            this.project = project;
            panel = new ProjectBrowser(project.getName(), this::reload,
                    (node, done) -> background(node.readBody::get, done));
        }

        @Override
        public void dispose() {
            disposed = true;
            revision++;
        }

        private void reload() {
            revision++;
            panel.scanning();
            background(this::scan, panel::scanned);
        }

        private List<SpringReader.Controller> scan() {
            var helper = PsiSearchHelper.getInstance(project);
            var scope = GlobalSearchScope.projectScope(project);
            Set<VirtualFile> files = new LinkedHashSet<>();
            for (String word : List.of("Controller","RestController")) {
                helper.processAllFilesWithWord(word,scope,file -> {
                    ProgressManager.checkCanceled();
                    if (file instanceof PsiJavaFile && file.getVirtualFile()!=null) files.add(file.getVirtualFile());
                    return true;
                },true);
            }
            var result=new ArrayList<SpringReader.Controller>();
            var manager=PsiManager.getInstance(project);
            for (var file: files) {
                ProgressManager.checkCanceled();
                if (file.isValid() && manager.findFile(file) instanceof PsiJavaFile f)
                    result.addAll(reader.read(f,file.getPath()));
            }
            result.sort(Comparator.comparing(SpringReader.Controller::name)
                    .thenComparing(SpringReader.Controller::qualifiedName)
                    .thenComparing(SpringReader.Controller::file));
            return result;
        }

        private <T> void background(Callable<T> work, Consumer<T> done) {
            int job = revision;
            ReadAction.nonBlocking(work).inSmartMode(project).withDocumentsCommitted(project)
                    .expireWith(this).expireWhen(()->job!=revision)
                    .finishOnUiThread(ModalityState.defaultModalityState(), result -> {
                        if (!disposed && job==revision) done.accept(result);
                    }).submit(AppExecutorUtil.getAppExecutorService()).onError(error -> {
                        if (!disposed && !project.isDisposed()) SwingUtilities.invokeLater(()->{
                            if (!disposed && job==revision && !project.isDisposed()) {
                                LOG.warn("Controller Map: could not read source",error);
                                done.accept(null);
                            }
                        });
                    });
        }

        @Override public Runnable jump(PsiElement element) {
            var ptr = SmartPointerManager.createPointer(element);
            return () -> {
                if (disposed || project.isDisposed()) return;
                PsiElement current = ptr.getElement();
                if (current==null || !current.isValid() || current.getContainingFile()==null) {
                    panel.status("源码已变更，请刷新"); return;
                }
                VirtualFile file = current.getContainingFile().getVirtualFile();
                if (file!=null && file.isValid())
                    new OpenFileDescriptor(project,file,current.getTextOffset()).navigate(true);
            };
        }

        @Override public Supplier<List<Node>> body(PsiMethod method) {
            var ptr = SmartPointerManager.createPointer(method);
            return () -> {
                PsiMethod current = ptr.getElement();
                return current == null ? null : CallTree.read(current, this, Set.of());
            };
        }
    }
}
