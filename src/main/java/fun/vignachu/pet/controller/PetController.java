package fun.vignachu.pet.controller;

import fun.vignachu.pet.model.AppState;
import fun.vignachu.pet.model.SkinData;
import fun.vignachu.pet.service.SkinManager;
import javafx.animation.AnimationTimer;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public class PetController {
    private enum PetState { IDLE, WALK, DRAG, FALL, INTERACT }

    private final Stage stage;
    private final Stage dashboardStage;
    private final ImageView imageView;
    private final Label bubbleLabel;
    private final SkinManager skinManager = new SkinManager();
    private final AppState appState = AppState.getInstance();
    private final Random random = new Random();

    // ✅ 修改：将 ContextMenu 提升为成员变量
    private final ContextMenu contextMenu = new ContextMenu();

    private PetState currentState = PetState.IDLE;
    private String currentFolder = "";
    private SkinData currentSkinData;

    private List<Image> currentFrames;
    private int frameIndex = 0;
    private long lastUpdate = 0;
    private double frameInterval = 0.2 * 1_000_000_000;

    private double xOffset, yOffset;
    private int moveDirection = 1;
    private double moveSpeed = 1.5;

    private double dragStartX, dragStartY;
    private boolean isDraggingReal = false;
    private static final double DRAG_THRESHOLD = 5.0;

    private double velocityY = 0;
    private static final double GRAVITY = 0.8;

    private long lastDecisionTime = 0;
    private long nextDecisionInterval = 3000;
    private final Rectangle2D screenBounds = Screen.getPrimary().getVisualBounds();

    private boolean movementLocked = false;

    private final AtomicInteger skinLoadToken = new AtomicInteger(0);

    private static final class FileDropHandlerHandle {
        private final Consumer<List<File>> handler;

        private FileDropHandlerHandle(Consumer<List<File>> handler) {
            this.handler = handler;
        }
    }

    private final List<FileDropHandlerHandle> fileDropHandlers = new ArrayList<>();

    public PetController(Stage stage, Stage dashboardStage) {
        this.stage = stage;
        this.dashboardStage = dashboardStage;

        this.imageView = new ImageView();
        this.imageView.setFitWidth(120);
        this.imageView.setPreserveRatio(true);

        this.bubbleLabel = new Label();
        this.bubbleLabel.setVisible(false);
        this.bubbleLabel.setWrapText(true);
        this.bubbleLabel.setMaxWidth(150);
        this.bubbleLabel.setStyle("-fx-background-color: white; -fx-background-radius: 10; -fx-border-color: #cccccc; -fx-border-radius: 10; -fx-padding: 8; -fx-effect: dropshadow(three-pass-box, rgba(0,0,0,0.2), 5, 0, 0, 2);");
        this.bubbleLabel.setFont(new Font("Microsoft YaHei", 12));

        VBox root = new VBox(5);
        root.setAlignment(Pos.BOTTOM_CENTER);
        root.getChildren().addAll(bubbleLabel, imageView);
        root.setStyle("-fx-background-color: transparent;");

        initEvents(root);

        Scene scene = new Scene(root, 200, 250);
        scene.setFill(Color.TRANSPARENT);
        stage.setScene(scene);

        stage.setX(screenBounds.getWidth() - 300);
        stage.setY(screenBounds.getHeight() - 250);

        // 先给一个占位图，确保窗口能“立刻出现”
        displayFallback();

        appState.currentSkinFolderProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null && !newVal.isEmpty()) requestLoadSkinAsync(newVal);
        });

        String initFolder = appState.currentSkinFolderProperty().get();
        if (initFolder != null && !initFolder.isEmpty()) {
            requestLoadSkinAsync(initFolder);
        }

        startLoop();
    }

    private void requestLoadSkinAsync(String folderName) {
        final int token = skinLoadToken.incrementAndGet();
        final String skinFolder = folderName;
        final double requestedWidth = imageView.getFitWidth();

        Thread t = new Thread(() -> {
            SkinData data = skinManager.loadSkinConfig(skinFolder);
            List<Image> idleFrames = skinManager.loadSkinImages(skinFolder, "idle_", requestedWidth);

            Platform.runLater(() -> {
                if (token != skinLoadToken.get()) return; // cancelled / superseded

                this.currentFolder = skinFolder;
                this.currentSkinData = data;
                this.currentState = PetState.IDLE;

                if (idleFrames != null && !idleFrames.isEmpty()) {
                    this.currentFrames = idleFrames;
                    this.frameIndex = 0;
                    this.imageView.setImage(idleFrames.get(0));
                } else {
                    displayFallback();
                }
            });
        }, "skin-loader");
        t.setDaemon(true);
        t.start();
    }

    private void startLoop() {
        new AnimationTimer() {
            @Override
            public void handle(long now) {
                updateAnimation(now);
                updatePhysicsAndBehavior(now);
            }
        }.start();
    }

    private void updatePhysicsAndBehavior(long now) {
        if (currentState == PetState.DRAG) return;
        if (currentState == PetState.FALL) {
            applyGravity();
            return;
        }

        if (movementLocked) {
            if (currentState == PetState.WALK) {
                switchState(PetState.IDLE);
            }
            return;
        }

        long currentTimeMillis = System.currentTimeMillis();
        if (currentTimeMillis - lastDecisionTime > nextDecisionInterval) {
            makeNewDecision();
            lastDecisionTime = currentTimeMillis;
        }
        if (currentState == PetState.WALK) {
            doWalk();
        }
    }

    private void applyGravity() {
        velocityY += GRAVITY;
        double nextY = stage.getY() + velocityY;
        double petBottomY = nextY + stage.getScene().getHeight();
        double screenBottomY = screenBounds.getHeight();

        if (petBottomY >= screenBottomY) {
            stage.setY(screenBottomY - stage.getScene().getHeight());
            velocityY = 0;
            switchState(PetState.IDLE);
            lastDecisionTime = System.currentTimeMillis();
        } else {
            stage.setY(nextY);
        }
    }

    private void makeNewDecision() {
        if (movementLocked) {
            switchState(PetState.IDLE);
            return;
        }
        if (currentState == PetState.INTERACT) {
            switchState(PetState.IDLE);
            return;
        }
        if (random.nextDouble() < 0.4) {
            moveDirection = random.nextBoolean() ? 1 : -1;
            switchState(PetState.WALK);
            nextDecisionInterval = 2000 + random.nextInt(3000);
        } else {
            switchState(PetState.IDLE);
            if (random.nextDouble() < 0.3) {
                trySaySomething("IDLE");
            }
            nextDecisionInterval = 3000 + random.nextInt(4000);
        }
    }

    private void doWalk() {
        if (movementLocked) {
            switchState(PetState.IDLE);
            return;
        }
        double currentX = stage.getX();
        double nextX = currentX + (moveSpeed * moveDirection);
        if (nextX < 0) {
            moveDirection = 1;
            switchState(PetState.WALK);
        } else if (nextX + stage.getWidth() > screenBounds.getWidth()) {
            moveDirection = -1;
            switchState(PetState.WALK);
        } else {
            stage.setX(nextX);
        }
        if (stage.getY() + stage.getScene().getHeight() < screenBounds.getHeight() - 10) {
            switchState(PetState.FALL);
        }
    }

    private void switchState(PetState newState) {
        if (this.currentState == newState && newState != PetState.WALK) return;
        if (movementLocked && newState == PetState.WALK) {
            newState = PetState.IDLE;
        }
        if (newState == PetState.FALL && this.currentState != PetState.FALL) {
            velocityY = 0;
        }
        this.currentState = newState;
        if (currentFolder == null || currentFolder.isEmpty()) {
            displayFallback();
            return;
        }
        String prefix = "idle_";
        switch (newState) {
            case IDLE:      prefix = "idle_"; break;
            case WALK:      prefix = (moveDirection == -1) ? "walk_left_" : "walk_right_"; break;
            case DRAG:      prefix = "drag_"; break;
            case INTERACT:  prefix = "interact_"; break;
            case FALL:      prefix = "drag_"; break;
        }
        List<Image> frames = skinManager.loadSkinImages(currentFolder, prefix, imageView.getFitWidth());
        if (frames == null || frames.isEmpty()) {
            if (!prefix.equals("idle_")) {
                frames = skinManager.loadSkinImages(currentFolder, "idle_", imageView.getFitWidth());
            }
        }
        if (frames != null && !frames.isEmpty()) {
            this.currentFrames = frames;
            this.frameIndex = 0;
            this.imageView.setImage(frames.get(0));
        } else {
            displayFallback();
        }
    }

    private void trySaySomething(String actionKey) {
        if (currentSkinData == null) return;
        var actions = currentSkinData.getActions();
        if (actions == null || !actions.containsKey(actionKey)) return;
        var actionConfig = actions.get(actionKey);
        List<String> texts = actionConfig.getTexts();
        if (texts != null && !texts.isEmpty()) {
            String text = texts.get(random.nextInt(texts.size()));
            showBubble(text);
        }
    }

    private void initEvents(VBox root) {
        // 初始化右键菜单基础项
        MenuItem itemDash = new MenuItem("打开控制台");
        itemDash.setOnAction(ev -> {
            dashboardStage.show();
            dashboardStage.toFront();
        });
        MenuItem itemExit = new MenuItem("退出");
        itemExit.setOnAction(ev -> System.exit(0));
        contextMenu.getItems().addAll(itemDash, itemExit);

        root.setOnMousePressed(e -> {
            xOffset = e.getSceneX();
            yOffset = e.getSceneY();
            dragStartX = e.getScreenX();
            dragStartY = e.getScreenY();
            isDraggingReal = false;
        });

        root.setOnMouseDragged(e -> {
            double dist = Math.sqrt(Math.pow(e.getScreenX() - dragStartX, 2) + Math.pow(e.getScreenY() - dragStartY, 2));
            if (dist > DRAG_THRESHOLD) {
                if (!isDraggingReal) {
                    isDraggingReal = true;
                    switchState(PetState.DRAG);
                    trySaySomething("DRAG");
                }
                stage.setX(e.getScreenX() - xOffset);
                stage.setY(e.getScreenY() - yOffset);
            }
        });

        root.setOnMouseReleased(e -> {
            if (isDraggingReal) {
                switchState(PetState.FALL);
            }
        });

        root.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.SECONDARY) {
                // ✅ 使用成员变量 contextMenu 显示
                contextMenu.show(root, e.getScreenX(), e.getScreenY());
            } else {
                if (!isDraggingReal) {
                    if (e.getClickCount() == 2) {
                        dashboardStage.show();
                        dashboardStage.toFront();
                    } else {
                        switchState(PetState.INTERACT);
                        trySaySomething("INTERACT");
                        lastDecisionTime = System.currentTimeMillis();
                        nextDecisionInterval = 2000;
                    }
                }
            }
        });

        // 文件拖拽到桌宠：交给插件注册的 handler 处理
        root.setOnDragOver(e -> {
            Dragboard db = e.getDragboard();
            boolean hasHandlers;
            synchronized (fileDropHandlers) {
                hasHandlers = !fileDropHandlers.isEmpty();
            }
            if (db != null && db.hasFiles() && hasHandlers) {
                e.acceptTransferModes(TransferMode.COPY);
            }
            e.consume();
        });

        root.setOnDragDropped(e -> {
            Dragboard db = e.getDragboard();
            boolean success = false;
            List<FileDropHandlerHandle> handlersSnapshot;
            synchronized (fileDropHandlers) {
                handlersSnapshot = fileDropHandlers.isEmpty() ? List.of() : List.copyOf(fileDropHandlers);
            }

            if (db != null && db.hasFiles() && !handlersSnapshot.isEmpty()) {
                List<File> files = List.copyOf(db.getFiles());
                for (FileDropHandlerHandle h : handlersSnapshot) {
                    if (h == null || h.handler == null) continue;
                    new Thread(() -> {
                        try {
                            h.handler.accept(files);
                        } catch (Exception ex) {
                            ex.printStackTrace();
                        }
                    }, "pet-file-drop-handler").start();
                }
                success = true;
            }
            e.setDropCompleted(success);
            e.consume();
        });
    }

    public Object addFileDropHandlerHandle(Consumer<List<File>> handler) {
        if (handler == null) return null;
        FileDropHandlerHandle handle = new FileDropHandlerHandle(handler);
        synchronized (fileDropHandlers) {
            fileDropHandlers.add(handle);
        }
        return handle;
    }

    public void removeFileDropHandlerHandle(Object handle) {
        if (!(handle instanceof FileDropHandlerHandle)) return;
        FileDropHandlerHandle h = (FileDropHandlerHandle) handle;
        synchronized (fileDropHandlers) {
            fileDropHandlers.remove(h);
        }
    }

    public void setMovementLocked(boolean locked) {
        this.movementLocked = locked;
        if (locked && currentState == PetState.WALK) {
            switchState(PetState.IDLE);
        }
    }

    // ✅ 新增：允许插件添加菜单项
    public void addContextMenuItem(String title, Runnable action) {
        addContextMenuItemHandle(title, action);
    }

    /**
     * 添加菜单项并返回句柄（用于插件禁用时移除）。
     */
    public MenuItem addContextMenuItemHandle(String title, Runnable action) {
        MenuItem item = new MenuItem(title);
        item.setOnAction(e -> action.run());
        Platform.runLater(() -> {
            // 插入到"退出"之前
            if (contextMenu.getItems().size() > 0) {
                contextMenu.getItems().add(contextMenu.getItems().size() - 1, item);
            } else {
                contextMenu.getItems().add(item);
            }
        });
        return item;
    }

    public void removeContextMenuItem(MenuItem item) {
        if (item == null) return;
        Platform.runLater(() -> contextMenu.getItems().remove(item));
    }

    public void showBubble(String text) {
        Platform.runLater(() -> {
            bubbleLabel.setText(text);
            bubbleLabel.setVisible(true);
            PauseTransition delay = new PauseTransition(Duration.seconds(3));
            delay.setOnFinished(e -> bubbleLabel.setVisible(false));
            delay.play();
        });
    }

    private void displayFallback() {
        this.currentFrames = List.of(getNullImage());
        this.frameIndex = 0;
        this.imageView.setImage(this.currentFrames.get(0));
    }

    private Image getNullImage() {
        int size = 64;
        WritableImage img = new WritableImage(size, size);
        PixelWriter pw = img.getPixelWriter();
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean isPink = (x < size / 2 && y < size / 2) || (x >= size / 2 && y >= size / 2);
                pw.setColor(x, y, isPink ? Color.MAGENTA : Color.BLACK);
            }
        }
        return img;
    }

    private void updateAnimation(long now) {
        if (currentFrames == null || currentFrames.isEmpty()) return;
        if (now - lastUpdate >= frameInterval) {
            imageView.setImage(currentFrames.get(frameIndex));
            frameIndex = (frameIndex + 1) % currentFrames.size();
            lastUpdate = now;
        }
    }
}