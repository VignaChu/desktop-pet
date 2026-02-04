package fun.vignachu.pet.plugin;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.api.PetPlugin;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.Separator;
import javafx.scene.control.Spinner;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.util.Duration;

public class TodoNotesPlugin implements PetPlugin {
    private static final String ID = "fun.vignachu.plugin.todo";

    private static final String STORE_FILE = "pets.json";

    private final ObjectMapper mapper = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    private volatile PetContext context;

    private volatile AllStore allStore = new AllStore();
    private volatile String activePetKey = "default";

    // 智能体（大模型）配置：存放在 <pluginFolder>/config.json
    private volatile AgentConfig agentConfig = new AgentConfig();
    private ExecutorService agentExecutor;

    // 每条用户消息一次“操作”ID：用于让工具调用幂等，避免 LLM 多步/重试导致重复新增
    private final ThreadLocal<String> currentOpId = new ThreadLocal<>();
    private final Map<String, Map<String, String>> opTodoKeyToId = new LinkedHashMap<>();

    private volatile Image cachedUserAvatar;
    private volatile Image cachedAgentAvatar;

    // 配置界面同步（插件管理 / TODO 内配置）
    private final List<ConfigUi> configUis = new ArrayList<>();

    private final ObservableList<TodoItem> todoItems = FXCollections.observableArrayList();
    private final ObservableList<ChatMessage> chatMessages = FXCollections.observableArrayList();

    private ScheduledExecutorService scheduler;
    private volatile boolean agentEnvLogged = false;
    private volatile boolean agentTlsDiagnosed = false;

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());

    private static final Pattern AFTER_PATTERN = Pattern.compile("(\\d+)\\s*(秒|分钟|min|m|小时|h|天|d)");
    private static final Pattern ABS_TIME_PATTERN = Pattern.compile("(今天|明天|后天)?\\s*(\\d{1,2})[:：](\\d{1,2})");
    private static final Pattern AFTER_CN_PATTERN = Pattern.compile("(半|[零一二两三四五六七八九十百]+)\\s*(秒|分钟|小时|天)");

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getName() {
        return "TODO 记事本";
    }

    @Override
    public void onEnable(PetContext context) {
        this.context = context;
        this.activePetKey = normalizePetKey(context);

        loadPluginConfig();

        loadAll();
        // data 被清空后，这里把 profile 从 config 兜回来
        applyProfileFallbackFromConfig();
        refreshUiModelsFromStore();

        Node mainTab = buildMainTab();
        context.addDashboardTab("任务管理模块", mainTab);

        startScheduler();
        startAgentExecutor();
        cachedUserAvatar = loadUserAvatarImage();
        cachedAgentAvatar = loadPetAvatarImage();
        context.say("任务小本本已开启~");
    }

    @Override
    public void onDisable(PetContext context) {
        stopScheduler();
        stopAgentExecutor();
    }

    @Override
    public Node createConfigPane(PetContext context) {
        this.context = context;
        this.activePetKey = normalizePetKey(context);
        loadPluginConfig();
        loadAll();
        applyProfileFallbackFromConfig();
        return buildConfigPane();
    }

    private void startAgentExecutor() {
        stopAgentExecutor();
        agentExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "todo-notes-agent");
            t.setDaemon(true);
            return t;
        });
    }

    private void runOnFx(Runnable r) {
        if (r == null) return;
        if (Platform.isFxApplicationThread()) r.run();
        else Platform.runLater(r);
    }

    private void stopAgentExecutor() {
        ExecutorService ex = agentExecutor;
        agentExecutor = null;
        if (ex != null) {
            try {
                ex.shutdownNow();
            } catch (Exception ignored) {
            }
        }
    }

    private void startScheduler() {
        stopScheduler();
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "todo-notes-reminder");
            t.setDaemon(true);
            return t;
        });

        scheduler.scheduleAtFixedRate(() -> {
            try {
                checkDueReminders();
            } catch (Exception ignored) {
            }
        }, 1, 1, TimeUnit.SECONDS);
    }

    private void stopScheduler() {
        ScheduledExecutorService s = scheduler;
        scheduler = null;
        if (s != null) {
            try {
                s.shutdownNow();
            } catch (Exception ignored) {
            }
        }
    }

    private void checkDueReminders() {
        PetStore store = getPetStore();
        if (store == null || store.reminders == null || store.reminders.isEmpty()) return;

        long now = System.currentTimeMillis();
        List<Reminder> due = new ArrayList<>();

        synchronized (this) {
            for (Reminder r : store.reminders) {
                if (r == null) continue;
                if (r.fired) continue;
                if (r.triggerAt <= now) {
                    r.fired = true;
                    due.add(r);
                }
            }
            if (!due.isEmpty()) {
                saveAll();
            }
        }

        if (due.isEmpty()) return;

        Platform.runLater(() -> {
            for (Reminder r : due) {
                showReminderPopup(r.text);
            }
        });
    }

    private Node buildMainTab() {
        VBox root = new VBox(10);
        root.setPadding(new Insets(12));

        Label title = new Label("任务管理模块");
        title.setStyle("-fx-font-size: 16px; -fx-font-weight: bold;");
        Label createdBy = new Label("created by vignachu");
        createdBy.setStyle("-fx-opacity: 0.7;");

        TabPane inner = new TabPane();
        inner.getTabs().add(new Tab("聊天", buildChatPane()));
        inner.getTabs().add(new Tab("TODO", buildTodoPane()));
        inner.getTabs().add(new Tab("配置", buildConfigPane()));
        inner.getTabs().forEach(t -> t.setClosable(false));

        root.getChildren().addAll(title, createdBy, inner);
        VBox.setVgrow(inner, Priority.ALWAYS);
        return root;
    }

    private Node buildChatPane() {
        VBox root = new VBox(10);
        root.setPadding(new Insets(10));

        ListView<ChatMessage> list = new ListView<>(chatMessages);
        list.setCellFactory(v -> new ChatBubbleCell());
        list.setFocusTraversable(false);

        TextField input = new TextField();
        input.setPromptText("例如：10分钟后提醒我喝水 / 1小时后提醒我去打工");

        Button send = new Button("发送");
        send.setDefaultButton(true);

        Runnable doSend = () -> {
            String text = input.getText();
            if (text == null || text.isBlank()) return;
            input.clear();

            addChat(true, text);

            // 名字类问题不走智能体，避免大模型胡诌/受人设影响
            if (isAskAgentName(text)) {
                addChat(false, "喵~ 我叫" + getPetDisplayNameForAgent() + "，也是你的任务提醒小助手！");
                return;
            }

            final String opId = UUID.randomUUID().toString();

            // 优先走“智能体模式”（更灵活的日程/任务语义解析）；失败则回退到规则解析
            if (agentConfig != null && agentConfig.enabled) {
                ExecutorService ex = agentExecutor;
                if (ex != null) {
                    ex.submit(() -> {
                        currentOpId.set(opId);
                        try {
                            AgentOutcome out = runAgentLoop(text);
                            runOnFx(() -> {
                                if (out != null && out.reply != null && !out.reply.isBlank()) {
                                    addChat(false, out.reply.trim());
                                }
                                if (out != null && out.handled) {
                                    return;
                                }
                                handleByRuleFallback(text);
                            });
                        } catch (Exception ignored) {
                            runOnFx(() -> handleByRuleFallback(text));
                        } finally {
                            currentOpId.remove();
                        }
                    });
                    return;
                }
            }

            try {
                currentOpId.set(opId);
                handleByRuleFallback(text);
            } finally {
                currentOpId.remove();
            }
        };

        send.setOnAction(e -> doSend.run());
        input.setOnAction(e -> doSend.run());

        HBox bottom = new HBox(8, input, send);
        bottom.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(input, Priority.ALWAYS);

        root.getChildren().addAll(list, bottom);
        VBox.setVgrow(list, Priority.ALWAYS);
        return root;
    }

    private void handleByRuleFallback(String text) {
        // 0) 询问名字
        if (isAskAgentName(text)) {
            addChat(false, "喵~ 我叫" + getPetDisplayNameForAgent() + "，也是你的任务提醒小助手！");
            return;
        }

        // 1) 相对时间提醒（支持阿拉伯数字与中文数字：10分钟 / 十分钟 / 半小时）
        ParsedReminder pr2 = parseReminderExtended(text);
        if (pr2 != null) {
            String todoText = pr2.taskText;
            long triggerAt = System.currentTimeMillis() + pr2.afterMillis;
            addTodo(todoText, triggerAt);
            addReminder(todoText, triggerAt);
            addChat(false, "好呀！我会在 " + humanizeDuration(pr2.afterMillis) + " 后提醒你：" + todoText);
            return;
        }

        // 2) “帮我记 / 记录一下 / 记一下” -> 直接新增 TODO（无提醒）
        String note = extractNoteText(text);
        if (note != null && !note.isBlank()) {
            addTodo(note.trim(), null);
            addChat(false, "记好啦：" + note.trim());
            return;
        }

        addChat(false, buildPositiveReply(text));
    }

    private Node buildTodoPane() {
        VBox root = new VBox(10);
        root.setPadding(new Insets(10));

        TableView<TodoItem> table = new TableView<>(todoItems);

        TableColumn<TodoItem, String> colText = new TableColumn<>("内容");
        colText.setCellValueFactory(c -> c.getValue().textProperty());
        colText.setPrefWidth(360);

        TableColumn<TodoItem, String> colDue = new TableColumn<>("提醒时间");
        colDue.setCellValueFactory(c -> c.getValue().dueTextProperty());
        colDue.setPrefWidth(160);

        TableColumn<TodoItem, String> colDone = new TableColumn<>("状态");
        colDone.setCellValueFactory(c -> c.getValue().doneTextProperty());
        colDone.setPrefWidth(80);

        table.getColumns().addAll(colText, colDue, colDone);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);

        Button btnAdd = new Button("新增");
        Button btnDone = new Button("完成/取消");
        Button btnDelete = new Button("删除");
        Button btnRemind = new Button("加提醒");

        btnAdd.setOnAction(e -> {
            TextInputDialog d = new TextInputDialog();
            d.setTitle("新增 TODO");
            d.setHeaderText("输入待办内容");
            d.showAndWait().ifPresent(text -> {
                if (text == null || text.isBlank()) return;
                addTodo(text.trim(), null);
                addChat(false, "收到！我先记下来了：" + text.trim());
            });
        });

        btnDone.setOnAction(e -> {
            TodoItem sel = table.getSelectionModel().getSelectedItem();
            if (sel == null) return;
            toggleDone(sel.id);
        });

        btnDelete.setOnAction(e -> {
            TodoItem sel = table.getSelectionModel().getSelectedItem();
            if (sel == null) return;
            deleteTodo(sel.id);
        });

        btnRemind.setOnAction(e -> {
            TodoItem sel = table.getSelectionModel().getSelectedItem();
            if (sel == null) return;

            TextInputDialog d = new TextInputDialog("10分钟");
            d.setTitle("添加提醒");
            d.setHeaderText("例如：10分钟 / 1小时 / 30秒");
            d.setContentText("多久后提醒：");

            d.showAndWait().ifPresent(raw -> {
                ParsedReminder pr = parseReminder(raw + "后提醒我 " + sel.text);
                if (pr == null) return;
                long triggerAt = System.currentTimeMillis() + pr.afterMillis;
                String t = sel.getText();
                setTodoDue(sel.id, triggerAt);
                addReminder(t, triggerAt);
                addChat(false, "好的，我会在 " + humanizeDuration(pr.afterMillis) + " 后提醒你：" + t);
            });
        });

        HBox tools = new HBox(8, btnAdd, btnRemind, btnDone, btnDelete);
        tools.setAlignment(Pos.CENTER_LEFT);

        root.getChildren().addAll(tools, table);
        VBox.setVgrow(table, Priority.ALWAYS);
        return root;
    }

    private Node buildConfigPane() {
        VBox root = new VBox(10);
        root.setPadding(new Insets(12));

        Label title = new Label("任务小本本 - 配置");
        title.setStyle("-fx-font-size: 14px; -fx-font-weight: bold;");

        TextField nickname = new TextField();
        nickname.setPromptText("称呼（桌宠怎么叫你）");

        ImageView avatarView = new ImageView();
        avatarView.setFitWidth(64);
        avatarView.setFitHeight(64);
        avatarView.setPreserveRatio(true);

        Button btnChooseAvatar = new Button("选择头像");
        Button btnSave = new Button("保存配置");
        Button btnReload = new Button("重新加载");
        Button btnTestProxy = new Button("测试代理连通");
        Button btnTestTcp = new Button("测试直连 TCP:443");

        Label saveHint = new Label();
        saveHint.setStyle("-fx-text-fill: #666666;");
        try {
            saveHint.setText("配置保存位置：" + getAgentConfigFile().getAbsolutePath() + "（清空数据不会删除这里）");
        } catch (Exception ignored) {
        }

        Separator sep = new Separator();

        CheckBox enableAgent = new CheckBox("开启智能体模式（通过大模型更灵活地识别日程/任务）");
        enableAgent.setSelected(agentConfig != null && agentConfig.enabled);

        TextField baseUrl = new TextField();
        baseUrl.setPromptText("API Base URL，例如：https://api.deepseek.com");
        baseUrl.setText(agentConfig == null ? "" : safe(agentConfig.baseUrl));

        TextField model = new TextField();
        model.setPromptText("模型名，例如：deepseek-chat");
        model.setText(agentConfig == null ? "" : safe(agentConfig.model));

        PasswordField apiKey = new PasswordField();
        apiKey.setPromptText("API Key（会保存到插件 config.json，仅保存在本地）");
        apiKey.setText(agentConfig == null ? "" : safe(agentConfig.apiKey));

        TextArea systemPrompt = new TextArea();
        systemPrompt.setPrefRowCount(5);
        systemPrompt.setWrapText(true);
        systemPrompt.setPromptText("系统提示词（可选）");
        systemPrompt.setText(agentConfig == null ? "" : safe(agentConfig.systemPrompt));

        Spinner<Integer> maxSteps = new Spinner<>(1, 6, agentConfig == null ? 3 : agentConfig.maxSteps, 1);
        maxSteps.setEditable(true);

        Spinner<Integer> historyTurns = new Spinner<>(0, 20, agentConfig == null ? 8 : agentConfig.historyTurns, 1);
        historyTurns.setEditable(true);

        CheckBox debugAgent = new CheckBox("在聊天中显示智能体调试信息");
        debugAgent.setSelected(agentConfig != null && agentConfig.debug);

        CheckBox trustAllCerts = new CheckBox("信任所有证书（仅开发/测试，解决 SSL 握手失败）");
        trustAllCerts.setSelected(agentConfig != null && agentConfig.trustAllCerts);
        trustAllCerts.setStyle("-fx-text-fill: #ff6666;");

        CheckBox forceHttp1 = new CheckBox("强制 HTTP/1.1（避免 ALPN/TLS 兼容性问题）");
        forceHttp1.setSelected(agentConfig != null && agentConfig.forceHttp1);

        CheckBox useConscrypt = new CheckBox("使用 Conscrypt (OpenSSL TLS)（已强制启用）");
        useConscrypt.setSelected(true);
        useConscrypt.setDisable(true);

        CheckBox useSystemProxy = new CheckBox("使用系统代理（HTTP/HTTPS）");
        useSystemProxy.setSelected(agentConfig != null && agentConfig.useSystemProxy);

        TextField proxyHost = new TextField();
        proxyHost.setPromptText("代理地址，例如：127.0.0.1");
        proxyHost.setText(agentConfig == null ? "" : safe(agentConfig.proxyHost));

        TextField proxyPort = new TextField();
        proxyPort.setPromptText("代理端口，例如：7890");
        proxyPort.setText(agentConfig == null ? "" : String.valueOf(agentConfig.proxyPort));

        TextField tlsProtocols = new TextField();
        tlsProtocols.setPromptText("TLS 协议版本，例如：TLSv1.2,TLSv1.3");
        tlsProtocols.setText(agentConfig == null ? "TLSv1.2,TLSv1.3" : safe(agentConfig.tlsProtocols));

        TextField tlsCiphers = new TextField();
        tlsCiphers.setPromptText("TLS 密码套件（可选，逗号分隔）");
        tlsCiphers.setText(agentConfig == null ? "" : safe(agentConfig.tlsCiphers));

        // 自动保存（防止忘记点保存导致配置丢失）
        final boolean[] isLoading = new boolean[]{true};
        ConfigUi ui = new ConfigUi(nickname, avatarView, enableAgent, baseUrl, model, apiKey,
            systemPrompt, maxSteps, historyTurns, debugAgent, trustAllCerts, forceHttp1,
            useConscrypt, useSystemProxy, proxyHost, proxyPort, tlsProtocols, tlsCiphers, isLoading);
        registerConfigUi(ui);
        PauseTransition autosaveDebounce = new PauseTransition(Duration.millis(650));
        Runnable scheduleAutoSave = () -> {
            if (isLoading[0]) return;
            autosaveDebounce.stop();
            autosaveDebounce.setOnFinished(ev -> {
                if (isLoading[0]) return;
                try {
                    // profile
                    synchronized (this) {
                        if (allStore.profile == null) allStore.profile = new UserProfile();
                        allStore.profile.nickname = nickname.getText() == null ? "" : nickname.getText().trim();
                        saveAll();
                    }

                    // agent
                    AgentConfig next = new AgentConfig();
                    next.enabled = enableAgent.isSelected();
                    next.baseUrl = baseUrl.getText() == null ? "" : baseUrl.getText().trim();
                    next.model = model.getText() == null ? "" : model.getText().trim();
                    next.apiKey = apiKey.getText() == null ? "" : apiKey.getText().trim();
                    next.systemPrompt = systemPrompt.getText() == null ? "" : systemPrompt.getText().trim();
                    next.maxSteps = maxSteps.getValue();
                    next.historyTurns = historyTurns.getValue();
                    next.debug = debugAgent.isSelected();
                    next.trustAllCerts = trustAllCerts.isSelected();
                    next.forceHttp1 = forceHttp1.isSelected();
                    next.useConscrypt = true;
                    next.useSystemProxy = useSystemProxy.isSelected();
                    next.proxyHost = proxyHost.getText() == null ? "" : proxyHost.getText().trim();
                    next.proxyPort = readInt(proxyPort.getText(), 0);
                    next.tlsProtocols = tlsProtocols.getText() == null ? "TLSv1.2,TLSv1.3" : tlsProtocols.getText().trim();
                    next.tlsCiphers = tlsCiphers.getText() == null ? "" : tlsCiphers.getText().trim();
                    agentConfig = next;
                    savePluginConfig();

                    syncConfigUis(ui);

                    saveHint.setText("已自动保存到：" + getAgentConfigFile().getAbsolutePath());
                } catch (Exception ex) {
                    saveHint.setText("自动保存失败：" + ex.getMessage());
                }
            });
            autosaveDebounce.playFromStart();
        };

        // 初始化 UI
        applyConfigToUi(ui);

        btnChooseAvatar.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("选择头像图片");
            fc.getExtensionFilters().addAll(
                    new FileChooser.ExtensionFilter("Images", "*.png", "*.jpg", "*.jpeg")
            );
            File chosen = fc.showOpenDialog(null);
            if (chosen == null) return;

            try {
                // 放到插件根目录，避免“清空数据”把头像删了
                File dir = ensurePluginDir();
                File out = new File(dir, "avatar" + getExtOrPng(chosen.getName()));
                Files.copy(chosen.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);

                synchronized (this) {
                    if (allStore.profile == null) allStore.profile = new UserProfile();
                    allStore.profile.avatarFile = out.getName();
                    saveAll();
                }

                // 同步写入 config（避免清空 data 后头像丢失）
                savePluginConfig();

                Image next = new Image(out.toURI().toString(), 96, 96, true, true);
                avatarView.setImage(next);
                cachedUserAvatar = next;
                syncConfigUis(ui);
            } catch (Exception ex) {
                ex.printStackTrace();
            }
        });

        btnSave.setOnAction(e -> {
            synchronized (this) {
                if (allStore.profile == null) allStore.profile = new UserProfile();
                allStore.profile.nickname = nickname.getText() == null ? "" : nickname.getText().trim();
                saveAll();
            }
            addChat(false, "配置已保存！我会叫你：" + displayNickname());

            // 保存智能体配置
            AgentConfig next = new AgentConfig();
            next.enabled = enableAgent.isSelected();
            next.baseUrl = baseUrl.getText() == null ? "" : baseUrl.getText().trim();
            next.model = model.getText() == null ? "" : model.getText().trim();
            next.apiKey = apiKey.getText() == null ? "" : apiKey.getText().trim();
            next.systemPrompt = systemPrompt.getText() == null ? "" : systemPrompt.getText().trim();
            next.maxSteps = maxSteps.getValue();
            next.historyTurns = historyTurns.getValue();
            next.debug = debugAgent.isSelected();
            next.trustAllCerts = trustAllCerts.isSelected();
            next.forceHttp1 = forceHttp1.isSelected();
            next.useConscrypt = true;
            next.useSystemProxy = useSystemProxy.isSelected();
            next.proxyHost = proxyHost.getText() == null ? "" : proxyHost.getText().trim();
            next.proxyPort = readInt(proxyPort.getText(), 0);
            next.tlsProtocols = tlsProtocols.getText() == null ? "TLSv1.2,TLSv1.3" : tlsProtocols.getText().trim();
            next.tlsCiphers = tlsCiphers.getText() == null ? "" : tlsCiphers.getText().trim();
            agentConfig = next;
            savePluginConfig();

            try {
                saveHint.setText("已保存到：" + getAgentConfigFile().getAbsolutePath());
            } catch (Exception ignored) {
            }

            // 更新缓存头像（聊天列表会按需重绘）
            cachedUserAvatar = loadUserAvatarImage();
            cachedAgentAvatar = loadPetAvatarImage();

            syncConfigUis(ui);
        });

        btnReload.setOnAction(e -> {
            loadAll();
            loadPluginConfig();
            applyConfigToUi(ui);
            syncConfigUis(ui);

            try {
                saveHint.setText("配置保存位置：" + getAgentConfigFile().getAbsolutePath() + "（清空数据不会删除这里）");
            } catch (Exception ignored) {
            }
        });

        btnTestProxy.setOnAction(e -> {
            AgentConfig tmp = new AgentConfig();
            tmp.enabled = enableAgent.isSelected();
            tmp.baseUrl = baseUrl.getText() == null ? "" : baseUrl.getText().trim();
            tmp.model = model.getText() == null ? "" : model.getText().trim();
            tmp.apiKey = apiKey.getText() == null ? "" : apiKey.getText().trim();
            tmp.systemPrompt = systemPrompt.getText() == null ? "" : systemPrompt.getText().trim();
            tmp.maxSteps = maxSteps.getValue();
            tmp.historyTurns = historyTurns.getValue();
            tmp.debug = debugAgent.isSelected();
            tmp.trustAllCerts = trustAllCerts.isSelected();
            tmp.forceHttp1 = forceHttp1.isSelected();
            tmp.useSystemProxy = useSystemProxy.isSelected();
            tmp.proxyHost = proxyHost.getText() == null ? "" : proxyHost.getText().trim();
            tmp.proxyPort = readInt(proxyPort.getText(), 0);
            tmp.tlsProtocols = tlsProtocols.getText() == null ? "TLSv1.2,TLSv1.3" : tlsProtocols.getText().trim();
            tmp.tlsCiphers = tlsCiphers.getText() == null ? "" : tlsCiphers.getText().trim();
            tmp.sanitize();

            saveHint.setText("正在测试代理连通...");

            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "todo-agent-proxy-test");
                t.setDaemon(true);
                return t;
            }).submit(() -> {
                try {
                    String result = testConnectivity(tmp);
                    runOnFx(() -> saveHint.setText(result));
                } catch (Exception ex) {
                    runOnFx(() -> saveHint.setText("代理测试失败：" + ex.getMessage()));
                }
            });
        });

        btnTestTcp.setOnAction(e -> {
            saveHint.setText("正在测试 TCP 直连...");
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "todo-agent-tcp-test");
                t.setDaemon(true);
                return t;
            }).submit(() -> {
                try {
                    String result = testTcp443();
                    runOnFx(() -> saveHint.setText(result));
                } catch (Exception ex) {
                    runOnFx(() -> saveHint.setText("TCP 测试失败：" + ex.getMessage()));
                }
            });
        });

        // 监听变化 -> 自动保存
        nickname.textProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        enableAgent.selectedProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        baseUrl.textProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        model.textProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        apiKey.textProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        systemPrompt.textProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        debugAgent.selectedProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        trustAllCerts.selectedProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        forceHttp1.selectedProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        useConscrypt.selectedProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        useSystemProxy.selectedProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        proxyHost.textProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        proxyPort.textProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        tlsProtocols.textProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        tlsCiphers.textProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        maxSteps.valueProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());
        historyTurns.valueProperty().addListener((obs, ov, nv) -> scheduleAutoSave.run());

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);

        grid.add(new Label("称呼"), 0, 0);
        grid.add(nickname, 1, 0);

        grid.add(new Label("头像"), 0, 1);
        grid.add(new HBox(10, avatarView, btnChooseAvatar), 1, 1);

        GridPane agentGrid = new GridPane();
        agentGrid.setHgap(10);
        agentGrid.setVgap(10);
        agentGrid.add(enableAgent, 0, 0, 2, 1);
        agentGrid.add(new Label("Base URL"), 0, 1);
        agentGrid.add(baseUrl, 1, 1);
        agentGrid.add(new Label("Model"), 0, 2);
        agentGrid.add(model, 1, 2);
        agentGrid.add(new Label("API Key"), 0, 3);
        agentGrid.add(apiKey, 1, 3);
        agentGrid.add(new Label("System"), 0, 4);
        agentGrid.add(systemPrompt, 1, 4);

        agentGrid.add(new Label("Max Steps"), 0, 5);
        agentGrid.add(maxSteps, 1, 5);

        agentGrid.add(new Label("History"), 0, 6);
        agentGrid.add(historyTurns, 1, 6);

        agentGrid.add(debugAgent, 1, 7);
        agentGrid.add(trustAllCerts, 1, 8);
        agentGrid.add(forceHttp1, 1, 9);
        agentGrid.add(useConscrypt, 1, 10);
        agentGrid.add(useSystemProxy, 1, 11);
        agentGrid.add(new Label("代理地址"), 0, 12);
        agentGrid.add(proxyHost, 1, 12);
        agentGrid.add(new Label("代理端口"), 0, 13);
        agentGrid.add(proxyPort, 1, 13);
        agentGrid.add(new Label("TLS 协议"), 0, 14);
        agentGrid.add(tlsProtocols, 1, 14);
        agentGrid.add(new Label("TLS 密码套件"), 0, 15);
        agentGrid.add(tlsCiphers, 1, 15);

        HBox actions = new HBox(10, btnSave, btnReload, btnTestProxy, btnTestTcp);
        actions.setAlignment(Pos.CENTER_LEFT);

        root.getChildren().addAll(title, grid, sep, agentGrid, actions, saveHint);

        isLoading[0] = false;
        return root;
    }

    private static final class ConfigUi {
        final TextField nickname;
        final ImageView avatarView;
        final CheckBox enableAgent;
        final TextField baseUrl;
        final TextField model;
        final PasswordField apiKey;
        final TextArea systemPrompt;
        final Spinner<Integer> maxSteps;
        final Spinner<Integer> historyTurns;
        final CheckBox debugAgent;
        final CheckBox trustAllCerts;
        final CheckBox forceHttp1;
        final CheckBox useConscrypt;
        final CheckBox useSystemProxy;
        final TextField proxyHost;
        final TextField proxyPort;
        final TextField tlsProtocols;
        final TextField tlsCiphers;
        final boolean[] isLoading;

        ConfigUi(TextField nickname,
                 ImageView avatarView,
                 CheckBox enableAgent,
                 TextField baseUrl,
                 TextField model,
                 PasswordField apiKey,
                 TextArea systemPrompt,
                 Spinner<Integer> maxSteps,
                 Spinner<Integer> historyTurns,
                 CheckBox debugAgent,
                 CheckBox trustAllCerts,
                 CheckBox forceHttp1,
                 CheckBox useConscrypt,
                 CheckBox useSystemProxy,
                 TextField proxyHost,
                 TextField proxyPort,
                 TextField tlsProtocols,
                 TextField tlsCiphers,
                 boolean[] isLoading) {
            this.nickname = nickname;
            this.avatarView = avatarView;
            this.enableAgent = enableAgent;
            this.baseUrl = baseUrl;
            this.model = model;
            this.apiKey = apiKey;
            this.systemPrompt = systemPrompt;
            this.maxSteps = maxSteps;
            this.historyTurns = historyTurns;
            this.debugAgent = debugAgent;
            this.trustAllCerts = trustAllCerts;
            this.forceHttp1 = forceHttp1;
            this.useConscrypt = useConscrypt;
            this.useSystemProxy = useSystemProxy;
            this.proxyHost = proxyHost;
            this.proxyPort = proxyPort;
            this.tlsProtocols = tlsProtocols;
            this.tlsCiphers = tlsCiphers;
            this.isLoading = isLoading;
        }
    }

    private void registerConfigUi(ConfigUi ui) {
        if (ui == null) return;
        synchronized (configUis) {
            configUis.add(ui);
        }
    }

    private void syncConfigUis(ConfigUi source) {
        List<ConfigUi> snapshot;
        synchronized (configUis) {
            snapshot = new ArrayList<>(configUis);
        }
        for (ConfigUi ui : snapshot) {
            if (ui == null || ui == source) continue;
            applyConfigToUi(ui);
        }
    }

    private void applyConfigToUi(ConfigUi ui) {
        if (ui == null) return;
        ui.isLoading[0] = true;
        try {
            UserProfile p = allStore.profile;
            ui.nickname.setText(p == null || p.nickname == null ? "" : p.nickname);
            Image img = loadUserAvatarImage();
            ui.avatarView.setImage(img);
            cachedUserAvatar = img;
            cachedAgentAvatar = loadPetAvatarImage();

            AgentConfig cfg = agentConfig;
            ui.enableAgent.setSelected(cfg != null && cfg.enabled);
            ui.baseUrl.setText(cfg == null ? "" : safe(cfg.baseUrl));
            ui.model.setText(cfg == null ? "" : safe(cfg.model));
            ui.apiKey.setText(cfg == null ? "" : safe(cfg.apiKey));
            ui.systemPrompt.setText(cfg == null ? "" : safe(cfg.systemPrompt));
            ui.maxSteps.getValueFactory().setValue(cfg == null ? 3 : cfg.maxSteps);
            ui.historyTurns.getValueFactory().setValue(cfg == null ? 8 : cfg.historyTurns);
            ui.debugAgent.setSelected(cfg != null && cfg.debug);
            ui.trustAllCerts.setSelected(cfg != null && cfg.trustAllCerts);
            ui.forceHttp1.setSelected(cfg != null && cfg.forceHttp1);
            ui.useConscrypt.setSelected(true);
            ui.useSystemProxy.setSelected(cfg != null && cfg.useSystemProxy);
            ui.proxyHost.setText(cfg == null ? "" : safe(cfg.proxyHost));
            ui.proxyPort.setText(cfg == null ? "" : String.valueOf(cfg.proxyPort));
            ui.tlsProtocols.setText(cfg == null ? "TLSv1.2,TLSv1.3" : safe(cfg.tlsProtocols));
            ui.tlsCiphers.setText(cfg == null ? "" : safe(cfg.tlsCiphers));
        } finally {
            ui.isLoading[0] = false;
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private File getAgentConfigFile() {
        PetContext c = context;
        if (c == null) return new File("config.json");
        File f = c.getConfigFile();
        return (f == null) ? new File("config.json") : f;
    }

    private volatile PluginConfig pluginConfig = new PluginConfig();

    private void loadPluginConfig() {
        try {
            File f = getAgentConfigFile();
            if (!f.exists()) {
                agentConfig = new AgentConfig();
                agentConfig.sanitize();
                pluginConfig = new PluginConfig();
                pluginConfig.agent = agentConfig;
                pluginConfig.profile = allStore == null ? null : allStore.profile;
                return;
            }

            com.fasterxml.jackson.databind.JsonNode root = mapper.readTree(f);
            if (root != null && (root.has("agent") || root.has("profile"))) {
                PluginConfig cfg = mapper.treeToValue(root, PluginConfig.class);
                if (cfg == null) cfg = new PluginConfig();
                cfg.sanitize();
                pluginConfig = cfg;
                agentConfig = cfg.agent == null ? new AgentConfig() : cfg.agent;
                agentConfig.sanitize();
                return;
            }

            // 兼容旧格式：config.json 直接就是 AgentConfig
            AgentConfig legacy = mapper.treeToValue(root, AgentConfig.class);
            if (legacy == null) legacy = new AgentConfig();
            legacy.sanitize();
            agentConfig = legacy;

            PluginConfig cfg = new PluginConfig();
            cfg.agent = legacy;
            cfg.profile = allStore == null ? null : allStore.profile;
            cfg.sanitize();
            pluginConfig = cfg;
        } catch (Exception ignored) {
            agentConfig = new AgentConfig();
            agentConfig.sanitize();
            pluginConfig = new PluginConfig();
            pluginConfig.agent = agentConfig;
            pluginConfig.profile = allStore == null ? null : allStore.profile;
        }
    }

    private void applyProfileFallbackFromConfig() {
        try {
            PluginConfig cfg = pluginConfig;
            if (cfg == null || cfg.profile == null) return;
            synchronized (this) {
                if (allStore == null) allStore = new AllStore();
                if (allStore.profile == null) allStore.profile = new UserProfile();
                if ((allStore.profile.nickname == null || allStore.profile.nickname.isBlank())
                        && cfg.profile.nickname != null && !cfg.profile.nickname.isBlank()) {
                    allStore.profile.nickname = cfg.profile.nickname;
                }
                if ((allStore.profile.avatarFile == null || allStore.profile.avatarFile.isBlank())
                        && cfg.profile.avatarFile != null && !cfg.profile.avatarFile.isBlank()) {
                    allStore.profile.avatarFile = cfg.profile.avatarFile;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void savePluginConfig() {
        try {
            File f = getAgentConfigFile();
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();

            // 备份（防止意外覆盖）
            if (f.exists()) {
                try {
                    File bak = new File(f.getParentFile(), f.getName() + ".bak");
                    Files.copy(f.toPath(), bak.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception ignored) {
                }
            }

            PluginConfig cfg = pluginConfig == null ? new PluginConfig() : pluginConfig;
            cfg.agent = agentConfig == null ? new AgentConfig() : agentConfig;
            synchronized (this) {
                cfg.profile = allStore == null ? null : allStore.profile;
            }
            cfg.sanitize();
            mapper.writeValue(f, cfg);
        } catch (Exception ignored) {
        }
    }

    // ===== yesimbot 风格：多轮「规划 -> 调用工具 -> 总结」智能体循环 =====

    private AgentOutcome runAgentLoop(String userText) {
        try {
            AgentConfig cfg = agentConfig;
            if (cfg == null || !cfg.enabled) return null;
            if (cfg.apiKey == null || cfg.apiKey.isBlank()) {
                AgentOutcome out = new AgentOutcome();
                out.handled = false;
                out.reply = "智能体未配置 API Key，已回退规则解析。";
                return out;
            }

            int max = Math.max(1, Math.min(6, cfg.maxSteps));
            int hist = Math.max(0, Math.min(20, cfg.historyTurns));

            // 重要：先放严格的 JSON/tool 规则，再附加用户自定义 persona，避免它把格式约束冲掉
            String sys = buildAgentSystemPrompt();
            if (cfg.systemPrompt != null && !cfg.systemPrompt.isBlank()) {
                sys = sys + "\n\n" + "风格/人设要求：" + cfg.systemPrompt.trim();
            }

            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", sys));

            // 给模型当前时间/时区上下文（方便输出 triggerAt/afterMillis）
            String nowCtx = "NOW: " + TIME_FMT.format(Instant.now()) + " TZ: " + ZoneId.systemDefault();
            messages.add(Map.of("role", "user", "content", nowCtx));

            // 带一点最近对话，帮助模型理解上下文
            if (hist > 0) {
                List<ChatMessage> tail = snapshotChatTail(hist);
                for (ChatMessage m : tail) {
                    if (m == null || m.text == null) continue;
                    messages.add(Map.of("role", m.fromUser ? "user" : "assistant", "content", m.text));
                }
            }

            // 当前输入
            messages.add(Map.of("role", "user", "content", userText));

            List<String> debugLines = new ArrayList<>();

            for (int step = 1; step <= max; step++) {
                AgentCallResult call = callAgentOnce(messages);
                if (call == null) {
                    AgentOutcome out = new AgentOutcome();
                    out.handled = false;
                    out.reply = "智能体请求失败（网络/接口不可用），已回退规则解析。";
                    return out;
                }
                AgentResponse resp = call.response;
                if (resp == null) {
                    if (cfg.debug) {
                        String body = call.rawBody == null ? "" : call.rawBody;
                        if (body.length() > 800) body = body.substring(0, 800) + "...";
                        String content = call.rawContent == null ? "" : call.rawContent;
                        if (content.length() > 800) content = content.substring(0, 800) + "...";

                        AgentOutcome out = new AgentOutcome();
                        out.handled = true;
                        out.reply = "[agent] 解析失败或服务返回非预期格式\n"
                                + "status=" + call.statusCode + "\n"
                                + (content.isBlank() ? "" : ("assistantContent=\n" + content + "\n"))
                                + (body.isBlank() ? "" : ("rawBody=\n" + body));
                        return out;
                    }
                    AgentOutcome out = new AgentOutcome();
                    out.handled = false;
                    out.reply = "智能体返回非预期格式，已回退规则解析。";
                    return out;
                }

                if (cfg.debug) {
                    debugLines.add("[agent step " + step + "] status=" + call.statusCode
                            + " tool_calls=" + (resp.tool_calls == null ? 0 : resp.tool_calls.size())
                            + " final=" + (resp.final_answer == null ? "" : resp.final_answer));
                }

                boolean didTool = false;
                if (resp.tool_calls != null && !resp.tool_calls.isEmpty()) {
                    for (AgentToolCall tc : resp.tool_calls) {
                        if (tc == null || tc.tool == null) continue;
                        String resultJson = runTool(tc);
                        if (cfg.debug) {
                            debugLines.add("  tool=" + tc.tool + " args=" + safe(tc.args == null ? "" : mapper.writeValueAsString(tc.args)));
                            debugLines.add("  result=" + resultJson);
                        }
                        messages.add(Map.of("role", "user", "content", "TOOL_RESULT " + tc.tool + ":" + resultJson));
                        didTool = true;
                    }
                }

                // 有 final_answer 就返回；没有 tool_calls 且也没有 final，就失败（交给 fallback）
                if (resp.final_answer != null && !resp.final_answer.isBlank()) {
                    String reply = resp.final_answer.trim();
                    if (cfg.debug && !debugLines.isEmpty()) {
                        reply = String.join("\n", debugLines) + "\n" + reply;
                    }
                    AgentOutcome out = new AgentOutcome();
                    out.handled = true;
                    out.reply = reply;
                    return out;
                }
                if (!didTool) {
                    // 模型既没有 tool_calls，也没有 final_answer：在 debug 模式下把原始输出吐出来，方便定位
                    if (cfg.debug) {
                        AgentOutcome out = new AgentOutcome();
                        out.handled = true;
                        String raw = call.rawContent == null ? "" : call.rawContent;
                        out.reply = String.join("\n", debugLines)
                                + "\n[agent] 无有效输出，raw=\n" + raw;
                        return out;
                    }
                    AgentOutcome out = new AgentOutcome();
                    out.handled = false;
                    out.reply = "智能体无有效输出，已回退规则解析。";
                    return out;
                }
            }

            // 超过最大步数：给一个温和提示
            AgentOutcome out = new AgentOutcome();
            out.handled = true;
            out.reply = "我有点没把你的意思完全吃透，要不要换个说法？\n例如：‘明天9:00提醒我开会’ / ‘新增TODO：整理相册’ / ‘列出待办’";
            return out;
        } catch (Exception ignored) {
            AgentOutcome out = new AgentOutcome();
            out.handled = false;
            out.reply = "智能体异常中断，已回退规则解析。";
            return out;
        }
    }

    private List<ChatMessage> snapshotChatTail(int n) {
        try {
            int size = chatMessages.size();
            int from = Math.max(0, size - n);
            return new ArrayList<>(chatMessages.subList(from, size));
        } catch (Exception e) {
            return List.of();
        }
    }

    private AgentCallResult callAgentOnce(List<Map<String, Object>> messages) throws Exception {
        AgentConfig cfg = agentConfig;
        if (cfg == null || !cfg.enabled) return null;
        if (cfg.apiKey == null || cfg.apiKey.isBlank()) return null;

        String base = (cfg.baseUrl == null || cfg.baseUrl.isBlank()) ? "https://api.deepseek.com" : cfg.baseUrl.trim();
        String model = (cfg.model == null || cfg.model.isBlank()) ? "deepseek-chat" : cfg.model.trim();

        logAgentEnvOnce();
        if (cfg.debug && !agentTlsDiagnosed) {
            agentTlsDiagnosed = true;
            logTlsDiagnostics(base, cfg);
        }
        logAgent("agent.begin enabled=true baseUrl=" + base + " model=" + model
            + " maxSteps=" + cfg.maxSteps + " historyTurns=" + cfg.historyTurns
            + " tlsProtocols=" + safe(cfg.tlsProtocols)
            + " tlsCiphers=" + safe(cfg.tlsCiphers)
            + " trustAllCerts=" + cfg.trustAllCerts
            + " forceHttp1=" + cfg.forceHttp1
            + " useConscrypt=" + cfg.useConscrypt
            + " useSystemProxy=" + cfg.useSystemProxy
            + " proxy=" + safe(cfg.proxyHost) + ":" + cfg.proxyPort
            + " debug=" + cfg.debug);

        Map<String, Object> req = new LinkedHashMap<>();
        req.put("model", model);
        req.put("messages", messages);
        req.put("temperature", 0.2);

        String body = mapper.writeValueAsString(req);

        String sniHost = null;
        try {
            sniHost = URI.create(base).getHost();
        } catch (Exception ignored) {
        }
        HttpClient client = buildHttpClient(cfg, null, sniHost);

        String base2 = base.replaceAll("/+$", "");

        HttpResponse<String> resp;
        try {
            resp = sendAgentRequestWithFallback(client, base2, cfg.apiKey.trim(), body);
        } catch (javax.net.ssl.SSLHandshakeException sslEx) {
            logAgent("agent.ssl_handshake_failed; retry TLSv1.2 only");
            try {
                HttpClient client2 = buildHttpClient(cfg, new String[]{"TLSv1.2"}, sniHost);
                resp = sendAgentRequestWithFallback(client2, base2, cfg.apiKey.trim(), body);
            } catch (javax.net.ssl.SSLHandshakeException sslEx2) {
                logAgent("agent.ssl_handshake_failed; retry TLSv1.3 only");
                try {
                    HttpClient client3 = buildHttpClient(cfg, new String[]{"TLSv1.3"}, sniHost);
                    resp = sendAgentRequestWithFallback(client3, base2, cfg.apiKey.trim(), body);
                } catch (Exception e3) {
                    AgentCallResult err = new AgentCallResult();
                    err.statusCode = 0;
                    err.rawBody = "exception: " + e3.getClass().getSimpleName() + ": " + e3.getMessage();
                    logAgent("agent.exception " + err.rawBody);
                    return err;
                }
            } catch (Exception e2) {
                AgentCallResult err = new AgentCallResult();
                err.statusCode = 0;
                err.rawBody = "exception: " + e2.getClass().getSimpleName() + ": " + e2.getMessage();
                logAgent("agent.exception " + err.rawBody);
                return err;
            }
        } catch (Exception e) {
            AgentCallResult err = new AgentCallResult();
            err.statusCode = 0;
            err.rawBody = "exception: " + e.getClass().getSimpleName() + ": " + e.getMessage();
            logAgent("agent.exception " + err.rawBody);
            return err;
        }
        if (resp == null) {
            AgentCallResult err = new AgentCallResult();
            err.statusCode = 0;
            err.rawBody = "exception: null response";
            logAgent("agent.exception " + err.rawBody);
            return err;
        }

        AgentCallResult out = new AgentCallResult();
        out.statusCode = resp.statusCode();
        out.rawBody = resp.body();

        logAgent("agent.response status=" + out.statusCode + " bodyBytes="
            + (out.rawBody == null ? 0 : out.rawBody.getBytes(java.nio.charset.StandardCharsets.UTF_8).length));

        if (resp.statusCode() / 100 != 2) {
            return out;
        }

        String bodyText = resp.body();
        @SuppressWarnings("unchecked")
        Map<String, Object> raw = mapper.readValue(bodyText, Map.class);
        String content = extractAssistantContent(raw);
        out.rawContent = content;

        String json = null;
        if (content != null && !content.isBlank()) {
            json = stripCodeFence(content.trim());
        }
        if (json == null || json.isBlank()) {
            json = extractFirstJsonObject(bodyText);
        }

        if (json == null || json.isBlank()) {
            logAgent("agent.parse empty_json contentPreview=" + previewText(content, 200));
        }

        if (json == null || json.isBlank()) {
            if (content != null && !content.isBlank()) {
                AgentResponse fallback = new AgentResponse();
                fallback.tool_calls = new ArrayList<>();
                fallback.final_answer = stripMarkdown(content).trim();
                fallback.sanitize();
                out.response = fallback;
            }
            return out;
        }

        try {
            AgentResponse ar = mapper.readValue(json, AgentResponse.class);
            if (ar != null) {
                ar.sanitize();
                out.response = ar;
            }
        } catch (Exception ignored) {
            logAgent("agent.parse failed direct_json; try_extract contentPreview=" + previewText(content, 200));
            // 兜底：尝试从 content 中提取 JSON 对象再解析
            String alt = extractFirstJsonObject(json);
            if (alt != null && !alt.isBlank()) {
                try {
                    AgentResponse ar2 = mapper.readValue(alt, AgentResponse.class);
                    if (ar2 != null) {
                        ar2.sanitize();
                        out.response = ar2;
                    }
                } catch (Exception ignored2) {
                    logAgent("agent.parse failed alt_json; rawBodyPreview=" + previewText(out.rawBody, 200));
                    // 留给上层在 debug 模式下展示 rawContent
                    if ((out.response == null || out.response.final_answer == null || out.response.final_answer.isBlank())
                            && content != null && !content.isBlank()) {
                        AgentResponse fallback = new AgentResponse();
                        fallback.tool_calls = new ArrayList<>();
                        fallback.final_answer = stripMarkdown(content).trim();
                        fallback.sanitize();
                        out.response = fallback;
                    }
                }
            }
        }
        return out;
    }

    private static String stripMarkdown(String text) {
        if (text == null) return "";
        String t = text;
        // 移除代码块与行内代码标记
        t = t.replaceAll("```[\\s\\S]*?```", " ");
        t = t.replaceAll("`([^`]*)`", "$1");

        // 链接与图片: [text](url) / ![alt](url)
        t = t.replaceAll("!\\[([^\\]]*)\\]\\([^\\)]*\\)", "$1");
        t = t.replaceAll("\\[([^\\]]+)\\]\\([^\\)]*\\)", "$1");

        // 标题/引用/列表标记
        t = t.replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "");
        t = t.replaceAll("(?m)^\\s{0,3}>\\s?", "");
        t = t.replaceAll("(?m)^\\s{0,3}[-*+]\\s+", "");
        t = t.replaceAll("(?m)^\\s{0,3}\\d+\\.\\s+", "");

        // 粗体/斜体/删除线
        t = t.replaceAll("\\*\\*([^*]+)\\*\\*", "$1");
        t = t.replaceAll("__([^_]+)__", "$1");
        t = t.replaceAll("\\*([^*]+)\\*", "$1");
        t = t.replaceAll("_([^_]+)_", "$1");
        t = t.replaceAll("~~([^~]+)~~", "$1");

        // 多余空白
        t = t.replaceAll("\\s+", " ").trim();
        return t;
    }

    private HttpClient buildHttpClient(AgentConfig cfg, String[] overrideProtocols, String sniHost) throws Exception {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(10));
        if (cfg != null && cfg.forceHttp1) {
            builder.version(HttpClient.Version.HTTP_1_1);
            logAgent("agent.http forceHttp1=true");
        }
        if (cfg != null) {
            if (cfg.proxyHost != null && !cfg.proxyHost.isBlank() && cfg.proxyPort > 0) {
                java.net.InetSocketAddress addr = new java.net.InetSocketAddress(cfg.proxyHost.trim(), cfg.proxyPort);
                builder.proxy(java.net.ProxySelector.of(addr));
                logAgent("agent.proxy manual=" + cfg.proxyHost + ":" + cfg.proxyPort);
            } else if (cfg.useSystemProxy) {
                builder.proxy(java.net.ProxySelector.getDefault());
                logAgent("agent.proxy system=enabled");
            }
        }
        javax.net.ssl.SSLParameters params = new javax.net.ssl.SSLParameters();
        boolean hasParams = false;

        javax.net.ssl.SSLContext sslContext = null;
        try {
            if (cfg != null && cfg.useConscrypt) {
                try {
                    // 尝试使用Conscrypt（如果可用）
                    Class<?> conscryptClass = Class.forName("org.conscrypt.Conscrypt");
                    java.lang.reflect.Method newProviderMethod = conscryptClass.getMethod("newProvider");
                    Object provider = newProviderMethod.invoke(null);
                    java.security.Security.insertProviderAt((java.security.Provider) provider, 1);
                    sslContext = javax.net.ssl.SSLContext.getInstance("TLS", "Conscrypt");
                    logAgent("agent.ssl provider=Conscrypt");
                } catch (Exception ignored) {
                    // Conscrypt不可用，使用默认SSL库
                    sslContext = javax.net.ssl.SSLContext.getInstance("TLS");
                }
            } else {
                sslContext = javax.net.ssl.SSLContext.getInstance("TLS");
            }
        } catch (Exception e) {
            sslContext = javax.net.ssl.SSLContext.getInstance("TLS");
        }

        if (cfg != null && cfg.trustAllCerts) {
            // 警告：仅用于开发/测试环境
            try {
                javax.net.ssl.TrustManager[] trustAll = new javax.net.ssl.TrustManager[]{
                    new javax.net.ssl.X509TrustManager() {
                        public java.security.cert.X509Certificate[] getAcceptedIssuers() { return null; }
                        public void checkClientTrusted(java.security.cert.X509Certificate[] certs, String authType) {}
                        public void checkServerTrusted(java.security.cert.X509Certificate[] certs, String authType) {}
                    }
                };
                sslContext.init(null, trustAll, new java.security.SecureRandom());
                builder.sslContext(sslContext);
                // 关闭主机名校验，避免自签/抓包代理导致的握手失败（仅开发/测试）
                params.setEndpointIdentificationAlgorithm("");
                hasParams = true;
                logAgent("agent.ssl trustAllCerts=true (hostname verification disabled)");
            } catch (Exception ignored) {}
        } else {
            try {
                sslContext.init(null, null, new java.security.SecureRandom());
                builder.sslContext(sslContext);
            } catch (Exception ignored) {
            }
        }

        if (overrideProtocols != null && overrideProtocols.length > 0) {
            params.setProtocols(overrideProtocols);
            hasParams = true;
            logAgent("agent.ssl overrideProtocols=" + String.join(",", overrideProtocols));
        } else if (cfg != null && cfg.tlsProtocols != null && !cfg.tlsProtocols.isBlank()) {
            try {
                String[] protocols = java.util.Arrays.stream(cfg.tlsProtocols.split("[,;\\s]+"))
                        .map(String::trim)
                        .filter(s -> !s.isBlank())
                        .toArray(String[]::new);
                if (protocols.length > 0) {
                    params.setProtocols(protocols);
                    hasParams = true;
                    logAgent("agent.ssl protocols=" + String.join(",", protocols));
                }
            } catch (Exception ignored) {
            }
        }

        if (cfg != null && cfg.tlsCiphers != null && !cfg.tlsCiphers.isBlank()) {
            try {
                String[] ciphers = java.util.Arrays.stream(cfg.tlsCiphers.split("[,;\\s]+"))
                        .map(String::trim)
                        .filter(s -> !s.isBlank())
                        .toArray(String[]::new);
                if (ciphers.length > 0) {
                    params.setCipherSuites(ciphers);
                    hasParams = true;
                    logAgent("agent.ssl ciphers=" + String.join(",", ciphers));
                }
            } catch (Exception ignored) {
            }
        }

        if (sniHost != null && !sniHost.isBlank()) {
            try {
                params.setServerNames(java.util.List.of(new javax.net.ssl.SNIHostName(sniHost)));
                hasParams = true;
                logAgent("agent.ssl sniHost=" + sniHost);
            } catch (Exception ignored) {
            }
        }

        if (hasParams) {
            builder.sslParameters(params);
        }
        return builder.build();
    }

    private HttpResponse<String> sendAgentRequestWithFallback(HttpClient client, String base2, String apiKey, String body) throws Exception {
        logAgent("agent.request url=" + base2 + "/chat/completions" + " bodyBytes="
                + body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        HttpResponse<String> resp = sendAgentRequest(client, base2 + "/chat/completions", apiKey, body);
        if (resp != null && resp.statusCode() == 404) {
            // 一些 OpenAI 兼容服务使用 /v1/chat/completions
            logAgent("agent.retry url=" + base2 + "/v1/chat/completions");
            resp = sendAgentRequest(client, base2 + "/v1/chat/completions", apiKey, body);
        }
        return resp;
    }

    private void logAgent(String msg) {
        try {
            if (msg == null) return;
            String line = "[todo-agent] " + msg;
            System.out.println(line);
        } catch (Exception ignored) {
        }
    }

    private void logAgentEnvOnce() {
        if (agentEnvLogged) return;
        agentEnvLogged = true;
        try {
            logAgent("env java.version=" + System.getProperty("java.version")
                    + " java.vendor=" + System.getProperty("java.vendor")
                    + " os=" + System.getProperty("os.name") + " " + System.getProperty("os.version")
                    + " arch=" + System.getProperty("os.arch"));
            logAgent("env https.protocols=" + System.getProperty("https.protocols")
                    + " jdk.tls.client.protocols=" + System.getProperty("jdk.tls.client.protocols"));
            logAgent("env proxy http=" + System.getProperty("http.proxyHost") + ":" + System.getProperty("http.proxyPort")
                    + " https=" + System.getProperty("https.proxyHost") + ":" + System.getProperty("https.proxyPort")
                    + " socks=" + System.getProperty("socksProxyHost") + ":" + System.getProperty("socksProxyPort"));
        } catch (Exception ignored) {
        }
    }

    private void logTlsDiagnostics(String baseUrl, AgentConfig cfg) {
        try {
            URI uri = URI.create(baseUrl);
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                logAgent("tls.diagnose invalid_baseUrl=" + baseUrl);
                return;
            }
            int port = uri.getPort();
            if (port <= 0) {
                port = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
            }

            javax.net.ssl.SSLContext sslContext = javax.net.ssl.SSLContext.getInstance("TLS");
            if (cfg != null && cfg.trustAllCerts) {
                javax.net.ssl.TrustManager[] trustAll = new javax.net.ssl.TrustManager[]{
                    new javax.net.ssl.X509TrustManager() {
                        public java.security.cert.X509Certificate[] getAcceptedIssuers() { return null; }
                        public void checkClientTrusted(java.security.cert.X509Certificate[] certs, String authType) {}
                        public void checkServerTrusted(java.security.cert.X509Certificate[] certs, String authType) {}
                    }
                };
                sslContext.init(null, trustAll, new java.security.SecureRandom());
            } else {
                sslContext.init(null, null, new java.security.SecureRandom());
            }

            javax.net.ssl.SSLSocketFactory factory = sslContext.getSocketFactory();
            try (java.net.Socket raw = new java.net.Socket()) {
                raw.connect(new java.net.InetSocketAddress(host, port), 6000);
                raw.setSoTimeout(8000);
                try (javax.net.ssl.SSLSocket socket = (javax.net.ssl.SSLSocket) factory.createSocket(raw, host, port, true)) {
                    if (cfg != null && cfg.tlsProtocols != null && !cfg.tlsProtocols.isBlank()) {
                        String[] protocols = java.util.Arrays.stream(cfg.tlsProtocols.split("[,;\\s]+"))
                                .map(String::trim)
                                .filter(s -> !s.isBlank())
                                .toArray(String[]::new);
                        if (protocols.length > 0) {
                            socket.setEnabledProtocols(protocols);
                        }
                    }

                    if (cfg != null && cfg.tlsCiphers != null && !cfg.tlsCiphers.isBlank()) {
                        String[] ciphers = java.util.Arrays.stream(cfg.tlsCiphers.split("[,;\\s]+"))
                                .map(String::trim)
                                .filter(s -> !s.isBlank())
                                .toArray(String[]::new);
                        if (ciphers.length > 0) {
                            socket.setEnabledCipherSuites(ciphers);
                        }
                    }

                    logAgent("tls.diagnose host=" + host + " port=" + port
                            + " enabledProtocols=" + String.join(",", socket.getEnabledProtocols())
                            + " enabledCiphers=" + socket.getEnabledCipherSuites().length);

                    socket.startHandshake();

                    javax.net.ssl.SSLSession session = socket.getSession();
                    logAgent("tls.diagnose negotiatedProtocol=" + session.getProtocol()
                            + " cipher=" + session.getCipherSuite());
                    try {
                        java.security.cert.Certificate[] chain = session.getPeerCertificates();
                        if (chain != null && chain.length > 0) {
                            java.security.cert.X509Certificate x = (java.security.cert.X509Certificate) chain[0];
                            logAgent("tls.diagnose peerSubject=" + x.getSubjectX500Principal());
                            logAgent("tls.diagnose peerIssuer=" + x.getIssuerX500Principal());
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception e) {
            logAgent("tls.diagnose failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private String testConnectivity(AgentConfig cfg) {
        String base = (cfg.baseUrl == null || cfg.baseUrl.isBlank()) ? "https://api.deepseek.com" : cfg.baseUrl.trim();
        String base2 = base.replaceAll("/+$", "");
        String sniHost = null;
        try {
            sniHost = URI.create(base).getHost();
        } catch (Exception ignored) {
        }

        try {
            HttpClient client = buildHttpClient(cfg, null, sniHost);
            HttpRequest req = HttpRequest.newBuilder(URI.create(base2 + "/"))
                    .timeout(java.time.Duration.ofSeconds(8))
                    .GET()
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            return "代理测试成功：status=" + resp.statusCode();
        } catch (Exception e) {
            return "代理测试失败：" + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private String testTcp443() {
        String host = "api.deepseek.com";
        int port = 443;
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(host, port), 5000);
            socket.setSoTimeout(5000);
            return "TCP 直连成功：" + host + ":" + port;
        } catch (Exception e) {
            return "TCP 直连失败：" + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private static String previewText(String text, int max) {
        if (text == null) return "";
        String t = text.replaceAll("\\s+", " ").trim();
        if (t.length() <= max) return t;
        return t.substring(0, max) + "...";
    }

    private HttpResponse<String> sendAgentRequest(HttpClient client, String url, String apiKey, String body) throws Exception {
        URI uri = URI.create(url);
        HttpRequest http = HttpRequest.newBuilder(uri)
                .timeout(java.time.Duration.ofSeconds(25))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(http, HttpResponse.BodyHandlers.ofString());
    }

    private String runTool(AgentToolCall tc) {
        try {
            String tool = tc.tool == null ? "" : tc.tool.trim();
            Map<String, Object> args = tc.args == null ? Map.of() : tc.args;

            if ("list_todos".equals(tool)) return toolListTodos(args);
            if ("add_todo".equals(tool)) return toolAddTodo(args);
            if ("add_reminder".equals(tool)) return toolAddReminder(args);
            if ("complete_todo".equals(tool)) return toolCompleteTodo(args);
            if ("delete_todo".equals(tool)) return toolDeleteTodo(args);
            if ("set_todo_due".equals(tool)) return toolSetTodoDue(args);
            if ("help".equals(tool)) return mapper.writeValueAsString(Map.of("ok", true));
            if ("noop".equals(tool)) return mapper.writeValueAsString(Map.of("ok", true));

            return mapper.writeValueAsString(Map.of("ok", false, "error", "unknown_tool"));
        } catch (Exception e) {
            try {
                return mapper.writeValueAsString(Map.of("ok", false, "error", "tool_exception", "message", e.getMessage()));
            } catch (Exception ignored) {
                return "{\"ok\":false}";
            }
        }
    }

    private String toolListTodos(Map<String, Object> args) throws Exception {
        // args 可选：onlyUndone=true, limit=50
        boolean onlyUndone = Boolean.parseBoolean(String.valueOf(args.getOrDefault("onlyUndone", "false")));
        int limit;
        try {
            Object v = args.get("limit");
            limit = v == null ? 200 : Integer.parseInt(String.valueOf(v));
        } catch (Exception e) {
            limit = 200;
        }
        if (limit < 1) limit = 1;
        if (limit > 500) limit = 500;

        List<TodoItemData> todos = snapshotTodosSorted();
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < todos.size(); i++) {
            TodoItemData d = todos.get(i);
            if (d == null) continue;
            if (onlyUndone && d.done) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("index", i);
            row.put("id", d.id);
            row.put("text", d.text);
            row.put("done", d.done);
            row.put("dueAt", d.dueAt);
            row.put("dueText", d.dueAt == null ? "" : TIME_FMT.format(Instant.ofEpochMilli(d.dueAt)));
            out.add(row);

            if (out.size() >= limit) break;
        }
        return mapper.writeValueAsString(Map.of(
                "ok", true,
                "count", out.size(),
                "todos", out
        ));
    }

    private String toolAddTodo(Map<String, Object> args) throws Exception {
        String text = readString(args.get("text"));
        if (text == null || text.isBlank()) text = "去做一件事";
        addTodo(text.trim(), null);
        return mapper.writeValueAsString(Map.of("ok", true));
    }

    private String toolAddReminder(Map<String, Object> args) throws Exception {
        String text = readString(args.get("text"));
        if (text == null || text.isBlank()) text = "去做一件事";

        Long triggerAt = readLong(args.get("triggerAt"));
        Long afterMillis = readLong(args.get("afterMillis"));

        if (triggerAt == null && afterMillis != null) {
            triggerAt = System.currentTimeMillis() + Math.max(0, afterMillis);
        }
        if (triggerAt == null) {
            // 兜底：尝试从文本里解析绝对/相对时间
            ParsedReminder pr = parseReminder(text);
            if (pr != null) {
                triggerAt = System.currentTimeMillis() + pr.afterMillis;
                text = pr.taskText;
            } else {
                Long abs = parseAbsoluteTimeMillis(text);
                if (abs != null) {
                    triggerAt = abs;
                }
            }
        }

        // 重要：避免模型重复调用 add_reminder 导致重复 todo
        TodoItemData todo = upsertTodo(text.trim(), triggerAt);
        if (triggerAt != null) {
            addReminder(text.trim(), triggerAt);
        }
        runOnFx(this::refreshUiModelsFromStore);
        return mapper.writeValueAsString(Map.of("ok", true, "id", todo == null ? "" : todo.id, "triggerAt", triggerAt));
    }

    private String toolCompleteTodo(Map<String, Object> args) throws Exception {
        TodoItemData target = resolveTodoTarget(args);
        if (target == null) return mapper.writeValueAsString(Map.of("ok", false, "error", "not_found"));
        toggleDone(target.id);
        return mapper.writeValueAsString(Map.of("ok", true, "id", target.id));
    }

    private String toolDeleteTodo(Map<String, Object> args) throws Exception {
        TodoItemData target = resolveTodoTarget(args);
        if (target == null) return mapper.writeValueAsString(Map.of("ok", false, "error", "not_found"));
        deleteTodo(target.id);
        return mapper.writeValueAsString(Map.of("ok", true, "id", target.id));
    }

    private String toolSetTodoDue(Map<String, Object> args) throws Exception {
        TodoItemData target = resolveTodoTarget(args);
        if (target == null) return mapper.writeValueAsString(Map.of("ok", false, "error", "not_found"));

        Long triggerAt = readLong(args.get("triggerAt"));
        Long afterMillis = readLong(args.get("afterMillis"));
        if (triggerAt == null && afterMillis != null) {
            triggerAt = System.currentTimeMillis() + Math.max(0, afterMillis);
        }
        if (triggerAt == null) return mapper.writeValueAsString(Map.of("ok", false, "error", "missing_time"));

        setTodoDue(target.id, triggerAt);
        addReminder(target.text, triggerAt);
        return mapper.writeValueAsString(Map.of("ok", true, "id", target.id, "triggerAt", triggerAt));
    }

    private List<TodoItemData> snapshotTodosSorted() {
        synchronized (this) {
            PetStore store = getPetStore();
            if (store.todos == null) return List.of();
            List<TodoItemData> list = new ArrayList<>(store.todos);
            list.sort(Comparator.comparingLong(d -> d == null ? 0L : d.createdAt));
            return list;
        }
    }

    private TodoItemData resolveTodoTarget(Map<String, Object> args) {
        List<TodoItemData> todos = snapshotTodosSorted();
        String id = readString(args.get("id"));
        Long index = readLong(args.get("index"));
        String query = readString(args.get("query"));

        if (id != null && !id.isBlank()) {
            for (TodoItemData d : todos) {
                if (d != null && Objects.equals(d.id, id.trim())) return d;
            }
        }

        if (index != null) {
            int i = index.intValue();
            if (i >= 0 && i < todos.size()) return todos.get(i);
        }

        if (query != null && !query.isBlank()) {
            String q = query.trim();
            // 先找包含
            for (TodoItemData d : todos) {
                if (d != null && d.text != null && d.text.contains(q)) return d;
            }
            // 再找相等（忽略空白）
            for (TodoItemData d : todos) {
                if (d != null && d.text != null && d.text.trim().equals(q)) return d;
            }
        }

        return null;
    }

    private static String readString(Object v) {
        if (v == null) return null;
        return String.valueOf(v);
    }

    private static Long readLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number) return ((Number) v).longValue();
        try {
            String s = v.toString();
            if (s == null) return null;
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static int readInt(Object v, int def) {
        if (v == null) return def;
        if (v instanceof Number) return ((Number) v).intValue();
        try {
            String s = v.toString();
            if (s == null || s.isBlank()) return def;
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static String extractAssistantContent(Map<String, Object> raw) {
        if (raw == null) return null;
        Object choices = raw.get("choices");
        if (!(choices instanceof List)) return null;
        List list = (List) choices;
        if (list.isEmpty()) return null;
        Object c0 = list.get(0);
        if (!(c0 instanceof Map)) return null;
        Map m = (Map) c0;
        Object msg = m.get("message");
        if (msg instanceof Map) {
            Map mm = (Map) msg;
            Object content = mm.get("content");
            return content == null ? null : String.valueOf(content);
        }
        return null;
    }

    private static String stripCodeFence(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.startsWith("```")) {
            int firstNl = t.indexOf('\n');
            if (firstNl >= 0) {
                t = t.substring(firstNl + 1);
            } else {
                t = t.substring(3);
            }
            int end = t.lastIndexOf("```");
            if (end >= 0) t = t.substring(0, end);
            return t.trim();
        }
        return t;
    }

    private static String extractFirstJsonObject(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty()) return null;

        int start = t.indexOf('{');
        if (start < 0) return null;

        int depth = 0;
        boolean inString = false;
        boolean escape = false;
        for (int i = start; i < t.length(); i++) {
            char c = t.charAt(i);
            if (inString) {
                if (escape) {
                    escape = false;
                } else if (c == '\\') {
                    escape = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }

            if (c == '"') {
                inString = true;
                continue;
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return t.substring(start, i + 1).trim();
                }
            }
        }
        return null;
    }

    private String buildAgentSystemPrompt() {
        String petName = getPetDisplayNameForAgent();
        return "你是一个桌面宠物的日程管理智能体，你的名字是『" + petName + "』。你可以通过调用工具来管理 TODO/提醒。\n"
                + "你必须严格输出一个 JSON 对象，不能输出解释，不能输出 Markdown。\n"
                + "\n"
                + "允许工具（tool_calls）：\n"
                + "- list_todos(args={})  -> 获取待办列表（返回 index/id/text/done/dueAt）\n"
                + "- add_todo(args={text})\n"
                + "- add_reminder(args={text, afterMillis?, triggerAt?})\n"
                + "- complete_todo(args={id?, index?, query?})\n"
                + "- delete_todo(args={id?, index?, query?})\n"
                + "- set_todo_due(args={id?, index?, query?, afterMillis?, triggerAt?})\n"
                + "- help(args={})\n"
                + "- noop(args={})\n"
                + "\n"
                + "输出 JSON schema：\n"
                + "{\n"
                + "  \"tool_calls\": [ {\"tool\": string, \"args\": object} ],\n"
                + "  \"final_answer\": string\n"
                + "}\n"
                + "\n"
                + "规则：\n"
                + "- 需要根据现有 TODO 决策时，先调用 list_todos，再基于 TOOL_RESULT 选择 index/id。\n"
                + "- 当你决定执行工具时，把 final_answer 置空或省略；执行完工具后再输出 final_answer。\n"
                + "- TOOL_RESULT 会以纯文本形式出现：'TOOL_RESULT <tool>:<json>'，其中 <json> 是工具返回的 JSON。\n"
                + "- 相对时间（例如‘10分钟后’）使用 afterMillis（毫秒）。绝对时间可用 triggerAt（毫秒时间戳）。\n";
    }

    private String getPetDisplayNameForAgent() {
        try {
            PetContext c = context;
            // 用户口头“桌宠叫啥”更倾向于皮肤文件夹名（例如 defo/Akong）
            String id = (c == null) ? null : c.getCurrentPetId();
            id = (id == null) ? "" : id.trim();
            if (!id.isBlank()) return id;

            String name = (c == null) ? null : c.getCurrentPetName();
            name = (name == null) ? "" : name.trim();
            if (!name.isBlank() && !"default".equalsIgnoreCase(name) && !"加载中...".equals(name)) {
                return name;
            }

            return "defo";
        } catch (Exception ignored) {
            return "defo";
        }
    }

    private static boolean isAskAgentName(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (t.isEmpty()) return false;
        return t.contains("你叫什么")
                || t.contains("你叫啥")
                || t.contains("你叫什")
                || t.equals("名字")
                || t.contains("名字是");
    }

    private void addChat(boolean fromUser, String text) {
        if (text == null) return;
        runOnFx(() -> chatMessages.add(new ChatMessage(fromUser, text)));
    }

    private String buildPositiveReply(String userText) {
        String t = userText == null ? "" : userText;
        if (t.contains("谢谢") || t.contains("辛苦")) {
            return "不客气！有你在我就很开心~";
        }
        if (t.contains("烦") || t.contains("累") || t.contains("难")) {
            return "抱抱，你已经很努力啦。要不要我帮你拆成几个小任务？";
        }
        if (t.contains("好") || t.contains("可以") || t.contains("行")) {
            return "好的！我们一起把今天过得漂漂亮亮的。";
        }
        return "我在呢！你说的我都记住啦。";
    }

    private void addTodo(String text, Long dueAt) {
        upsertTodo(text, dueAt);
        runOnFx(this::refreshUiModelsFromStore);
    }

    private static String normalizeTodoText(String text) {
        if (text == null) return "";
        String t = text.trim();
        if (t.isEmpty()) return "";
        return t.replaceAll("\\s+", " ");
    }

    private static boolean nearlySameTime(Long a, Long b, long toleranceMs) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return Math.abs(a - b) <= toleranceMs;
    }

    private static String makeTodoKey(String normText, Long dueAt) {
        long bucket = (dueAt == null) ? -1L : (dueAt / 1000L); // 秒级，避免毫秒误差
        return normText + "|" + bucket;
    }

    private void recordOpTodoKey(String opId, String key, String todoId) {
        if (opId == null || key == null || todoId == null) return;
        synchronized (opTodoKeyToId) {
            Map<String, String> m = opTodoKeyToId.get(opId);
            if (m == null) {
                m = new LinkedHashMap<>();
                opTodoKeyToId.put(opId, m);
            }
            m.put(key, todoId);

            // 简单限流：只保留最近 50 个 op
            while (opTodoKeyToId.size() > 50) {
                String first = opTodoKeyToId.keySet().iterator().next();
                opTodoKeyToId.remove(first);
            }
        }
    }

    private String findOpTodoId(String opId, String key) {
        if (opId == null || key == null) return null;
        synchronized (opTodoKeyToId) {
            Map<String, String> m = opTodoKeyToId.get(opId);
            if (m == null) return null;
            return m.get(key);
        }
    }

    /**
     * 幂等新增：
     * - 同一文本（规范化后）在短时间内重复写入会复用同一条。
     * - 如果先 add_todo（无 due）再 add_reminder（有 due），会把 due 写回同一条而不是新增。
     */
    private TodoItemData upsertTodo(String text, Long dueAt) {
        String norm = normalizeTodoText(text);
        if (norm.isBlank()) norm = "去做一件事";

        String opId = currentOpId.get();

        // 先走 op 级幂等：同一条用户消息内，无论隔多久，都复用同一个 todo
        if (opId != null) {
            String keyExact = makeTodoKey(norm, dueAt);
            String idExact = findOpTodoId(opId, keyExact);
            if (idExact == null && dueAt != null) {
                // 兼容：先 add_todo（无 due）后 add_reminder（有 due）
                idExact = findOpTodoId(opId, makeTodoKey(norm, null));
            }
            if (idExact != null) {
                synchronized (this) {
                    PetStore store = getPetStore();
                    if (store.todos != null) {
                        for (TodoItemData d : store.todos) {
                            if (d != null && Objects.equals(d.id, idExact)) {
                                if (dueAt != null) d.dueAt = dueAt;
                                saveAll();
                                return d;
                            }
                        }
                    }
                }
            }
        }

        synchronized (this) {
            PetStore store = getPetStore();
            if (store.todos == null) store.todos = new ArrayList<>();

            long now = System.currentTimeMillis();
            long window = 5_000L; // 非 op 情况下：5 秒内的重复调用视为同一次
            long tol = 1_000L; // dueAt 允许 1 秒误差

            // 先找“最近同文本”的 todo
            TodoItemData best = null;
            for (TodoItemData d : store.todos) {
                if (d == null || d.text == null) continue;
                if (d.done) continue;
                if (!normalizeTodoText(d.text).equals(norm)) continue;
                if (Math.abs(now - d.createdAt) > window) continue;

                // 有 dueAt：优先复用 due 相同的；其次复用 due 为空的（用于 add_todo + add_reminder 串联）
                if (dueAt != null) {
                    if (nearlySameTime(d.dueAt, dueAt, tol)) {
                        best = d;
                        break;
                    }
                    if (d.dueAt == null) {
                        best = d;
                        // 不 break，看看有没有 due 更匹配的
                    }
                } else {
                    if (d.dueAt == null) {
                        best = d;
                        break;
                    }
                }
            }

            if (best != null) {
                if (dueAt != null && (best.dueAt == null || !nearlySameTime(best.dueAt, dueAt, tol))) {
                    best.dueAt = dueAt;
                }
                saveAll();

                if (opId != null) {
                    recordOpTodoKey(opId, makeTodoKey(norm, best.dueAt), best.id);
                    // 同时也记录无 due 的 key，方便后续升级
                    if (best.dueAt == null) recordOpTodoKey(opId, makeTodoKey(norm, null), best.id);
                }
                return best;
            }

            TodoItemData d = new TodoItemData();
            d.id = UUID.randomUUID().toString();
            d.text = norm;
            d.createdAt = now;
            d.done = false;
            d.dueAt = dueAt;
            store.todos.add(d);
            saveAll();

            if (opId != null) {
                recordOpTodoKey(opId, makeTodoKey(norm, d.dueAt), d.id);
                if (d.dueAt == null) recordOpTodoKey(opId, makeTodoKey(norm, null), d.id);
            }
            return d;
        }
    }

    private void setTodoDue(String id, long dueAt) {
        synchronized (this) {
            PetStore store = getPetStore();
            if (store.todos == null) return;
            for (TodoItemData d : store.todos) {
                if (d != null && Objects.equals(d.id, id)) {
                    d.dueAt = dueAt;
                    break;
                }
            }
            saveAll();
        }
        runOnFx(this::refreshUiModelsFromStore);
    }

    private void toggleDone(String id) {
        synchronized (this) {
            PetStore store = getPetStore();
            if (store.todos == null) return;
            for (TodoItemData d : store.todos) {
                if (d != null && Objects.equals(d.id, id)) {
                    d.done = !d.done;
                    break;
                }
            }
            saveAll();
        }
        runOnFx(this::refreshUiModelsFromStore);
    }

    private void deleteTodo(String id) {
        synchronized (this) {
            PetStore store = getPetStore();
            if (store.todos != null) {
                store.todos.removeIf(d -> d != null && Objects.equals(d.id, id));
            }
            saveAll();
        }
        runOnFx(this::refreshUiModelsFromStore);
    }

    private void addReminder(String text, long triggerAt) {
        synchronized (this) {
            PetStore store = getPetStore();
            if (store.reminders == null) store.reminders = new ArrayList<>();

            // 幂等：避免模型重复调用导致重复 reminder
            String norm = normalizeTodoText(text);
            long tol = 1_000L;
            for (Reminder r0 : store.reminders) {
                if (r0 == null) continue;
                if (r0.fired) continue;
                if (r0.text == null) continue;
                if (!normalizeTodoText(r0.text).equals(norm)) continue;
                if (Math.abs(r0.triggerAt - triggerAt) <= tol) {
                    return;
                }
            }

            Reminder r = new Reminder();
            r.id = UUID.randomUUID().toString();
            r.text = text;
            r.triggerAt = triggerAt;
            r.fired = false;
            store.reminders.add(r);
            saveAll();
        }
    }

    private void showReminderPopup(String text) {
        try {
            Stage stage = new Stage();
            stage.initModality(Modality.NONE);
            stage.setAlwaysOnTop(true);
            stage.setTitle("提醒");

            ImageView avatar = new ImageView();
            avatar.setFitWidth(48);
            avatar.setFitHeight(48);
            avatar.setPreserveRatio(true);

            Image img = loadPetAvatarImage();
            if (img != null) avatar.setImage(img);

            Label msg = new Label(text == null ? "" : text);
            msg.setWrapText(true);

            Button ok = new Button("知道啦");
            ok.setOnAction(e -> stage.close());

            VBox center = new VBox(8, msg, ok);
            center.setAlignment(Pos.CENTER_LEFT);

            HBox root = new HBox(10, avatar, center);
            root.setPadding(new Insets(12));
            root.setAlignment(Pos.CENTER_LEFT);

            stage.setScene(new Scene(root, 360, 140));
            stage.show();
        } catch (Exception ignored) {
        }
    }

    private Image loadPetAvatarImage() {
        try {
            PetContext c = this.context;
            if (c == null) return null;

            File skinsDir = c.getSkinsDir();
            String petId = normalizePetKey(c);
            if (skinsDir == null || petId == null || petId.isBlank()) return null;

            File petDir = new File(skinsDir, petId);
            File imgDir = new File(petDir, "img");
            if (!imgDir.exists() || !imgDir.isDirectory()) return null;

            // 优先找一个常见文件名，否则随便拿一张 png
            File preferred = new File(imgDir, "idle_1.png");
            if (preferred.exists()) {
                return new Image(preferred.toURI().toString(), 64, 64, true, true);
            }

            File[] pngs = imgDir.listFiles(f -> f.isFile() && f.getName().toLowerCase().endsWith(".png"));
            if (pngs != null && pngs.length > 0) {
                return new Image(pngs[0].toURI().toString(), 64, 64, true, true);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private Image loadUserAvatarImage() {
        try {
            UserProfile p = allStore.profile;
            if (p == null) return null;
            String name = p.avatarFile;
            if (name == null || name.isBlank()) return null;

            // 优先插件根目录（新位置），再兼容旧 data 目录
            File f1 = new File(ensurePluginDir(), name);
            if (f1.exists()) {
                return new Image(f1.toURI().toString(), 96, 96, true, true);
            }
            File f2 = new File(ensureDataDir(), name);
            if (f2.exists()) {
                return new Image(f2.toURI().toString(), 96, 96, true, true);
            }
            return null;
        } catch (Exception ignored) {
        }
        return null;
    }

    private Image getUserAvatarThumb() {
        Image img = cachedUserAvatar;
        if (img != null) return img;
        img = loadUserAvatarImage();
        cachedUserAvatar = img;
        return img;
    }

    private Image getAgentAvatarThumb() {
        Image img = cachedAgentAvatar;
        if (img != null) return img;
        img = loadPetAvatarImage();
        cachedAgentAvatar = img;
        return img;
    }

    private static void forceSquare(ImageView iv, double size) {
        iv.setFitWidth(size);
        iv.setFitHeight(size);
        iv.setPreserveRatio(false);
        Rectangle clip = new Rectangle(size, size);
        clip.setArcWidth(6);
        clip.setArcHeight(6);
        iv.setClip(clip);
        iv.setSmooth(true);
        iv.setCache(true);
    }

    private final class ChatBubbleCell extends ListCell<ChatMessage> {
        private final HBox root = new HBox(8);
        private final Region spacer = new Region();
        private final ImageView avatar = new ImageView();
        private final Label bubble = new Label();
        private final VBox bubbleWrap = new VBox(2);

        ChatBubbleCell() {
            bubble.setWrapText(true);
            bubble.setMaxWidth(420);
            bubble.setPadding(new Insets(8, 10, 8, 10));
            bubbleWrap.getChildren().add(bubble);
            HBox.setHgrow(spacer, Priority.ALWAYS);
            forceSquare(avatar, 32);
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            setPadding(new Insets(4, 6, 4, 6));
        }

        @Override
        protected void updateItem(ChatMessage item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setGraphic(null);
                return;
            }

            String text = item.text == null ? "" : item.text;
            bubble.setText(text);

            root.getChildren().clear();
            if (item.fromUser) {
                avatar.setImage(getUserAvatarThumb());
                bubble.setStyle("-fx-background-color: #95ec69; -fx-background-radius: 10; -fx-text-fill: #000000;");
                root.setAlignment(Pos.TOP_RIGHT);
                root.getChildren().addAll(spacer, bubbleWrap, avatar);
            } else {
                avatar.setImage(getAgentAvatarThumb());
                bubble.setStyle("-fx-background-color: #ffffff; -fx-background-radius: 10; -fx-text-fill: #000000; -fx-border-color: #e6e6e6; -fx-border-radius: 10;");
                root.setAlignment(Pos.TOP_LEFT);
                root.getChildren().addAll(avatar, bubbleWrap, spacer);
            }

            setGraphic(root);
        }
    }

    private static String extractNoteText(String text) {
        if (text == null) return null;
        String t = text.trim();
        if (t.isEmpty()) return null;

        // 常见口令
        String[] prefixes = new String[]{
                "帮我记", "帮我记录", "记录一下", "记一下", "记：", "记:", "备忘：", "备忘:", "备忘录：", "备忘录:"};
        for (String p : prefixes) {
            if (t.startsWith(p)) {
                String out = t.substring(p.length()).trim();
                return out.isEmpty() ? null : out;
            }
        }

        // 句子中包含“帮我记/记录”
        int idx = t.indexOf("帮我记");
        if (idx >= 0) {
            String out = t.substring(idx + 3).trim();
            return out.isEmpty() ? null : out;
        }
        idx = t.indexOf("记录");
        if (idx >= 0) {
            String out = t.substring(idx + 2).trim();
            if (out.startsWith("一下")) out = out.substring(2).trim();
            return out.isEmpty() ? null : out;
        }

        return null;
    }

    private static ParsedReminder parseReminderExtended(String text) {
        if (text == null) return null;
        String t = text.trim();
        if (t.isEmpty()) return null;

        // 1) 阿拉伯数字：10分钟
        ParsedReminder pr = parseReminder(t);
        if (pr != null) return pr;

        // 2) 中文数字/半：十分钟 / 半小时
        Matcher m = AFTER_CN_PATTERN.matcher(t);
        if (!m.find()) return null;

        String num = m.group(1);
        String unit = m.group(2);
        double qty;
        if ("半".equals(num)) {
            qty = 0.5;
        } else {
            Integer n = parseChineseInt(num);
            if (n == null) return null;
            qty = n;
        }

        long millis;
        if (unit.contains("秒")) millis = (long) Math.round(qty * 1000d);
        else if (unit.contains("分钟")) millis = (long) Math.round(qty * 60_000d);
        else if (unit.contains("小时")) millis = (long) Math.round(qty * 3_600_000d);
        else if (unit.contains("天")) millis = (long) Math.round(qty * 86_400_000d);
        else return null;

        // 尝试从“后/再/就/要/去”提取任务
        String rest = t.substring(m.end()).trim();
        rest = rest.replaceFirst("^(后|之后|再|就|要|去|得|需要)?", "").trim();
        // 常见结构：“我十分钟后要取外卖”
        rest = rest.replaceFirst("^(我)?", "").trim();
        rest = rest.replaceFirst("^(要|去|得|需要)?", "").trim();

        if (rest.isBlank()) rest = "去做一件事";

        ParsedReminder out = new ParsedReminder();
        out.afterMillis = Math.max(0, millis);
        out.taskText = rest;
        return out;
    }

    private static Integer parseChineseInt(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;

        int total = 0;
        int section = 0;
        int number = 0;

        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            Integer digit = chineseDigit(c);
            if (digit != null) {
                number = digit;
                continue;
            }
            int unit = chineseUnit(c);
            if (unit > 0) {
                if (number == 0) number = 1;
                section += number * unit;
                number = 0;
                continue;
            }
            return null;
        }

        section += number;
        total += section;
        return total;
    }

    private static Integer chineseDigit(char c) {
        if (c == '零') return 0;
        if (c == '一') return 1;
        if (c == '二' || c == '两') return 2;
        if (c == '三') return 3;
        if (c == '四') return 4;
        if (c == '五') return 5;
        if (c == '六') return 6;
        if (c == '七') return 7;
        if (c == '八') return 8;
        if (c == '九') return 9;
        return null;
    }

    private static int chineseUnit(char c) {
        if (c == '十') return 10;
        if (c == '百') return 100;
        return 0;
    }

    private String displayNickname() {
        UserProfile p = allStore.profile;
        if (p != null && p.nickname != null && !p.nickname.isBlank()) {
            return p.nickname.trim();
        }
        return "小伙伴";
    }

    private String normalizePetKey(PetContext context) {
        if (context == null) return "default";
        String id = context.getCurrentPetId();
        if (id == null || id.isBlank()) return "default";
        return id.trim();
    }

    private synchronized PetStore getPetStore() {
        if (allStore == null) allStore = new AllStore();
        if (allStore.pets == null) allStore.pets = new LinkedHashMap<>();
        PetStore ps = allStore.pets.get(activePetKey);
        if (ps == null) {
            ps = new PetStore();
            ps.todos = new ArrayList<>();
            ps.reminders = new ArrayList<>();
            allStore.pets.put(activePetKey, ps);
        }
        return ps;
    }

    private void refreshUiModelsFromStore() {
        PetStore ps = getPetStore();
        List<TodoItem> ui = new ArrayList<>();
        if (ps.todos != null) {
            for (TodoItemData d : ps.todos) {
                if (d == null) continue;
                ui.add(TodoItem.from(d));
            }
        }
        todoItems.setAll(ui);
    }

    private Long parseAbsoluteTimeMillis(String text) {
        try {
            if (text == null) return null;
            Matcher m = ABS_TIME_PATTERN.matcher(text);
            if (!m.find()) return null;

            String dayWord = m.group(1);
            int hh = Integer.parseInt(m.group(2));
            int mm = Integer.parseInt(m.group(3));
            if (hh < 0 || hh > 23 || mm < 0 || mm > 59) return null;

            LocalDate base = LocalDate.now();
            if ("明天".equals(dayWord)) base = base.plusDays(1);
            else if ("后天".equals(dayWord)) base = base.plusDays(2);
            // 今天/空：不变

            LocalDateTime dt = LocalDateTime.of(base, LocalTime.of(hh, mm));
            return dt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (Exception ignored) {
            return null;
        }
    }

    private File ensureDataDir() {
        PetContext c = context;
        File dir = (c == null) ? null : c.getDataFolder();
        if (dir == null) {
            dir = new File(".", "data");
        }
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private File ensurePluginDir() {
        PetContext c = context;
        File dir = (c == null) ? null : c.getPluginFolder();
        if (dir == null) {
            dir = new File(".");
        }
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private File getStoreFile() {
        return new File(ensureDataDir(), STORE_FILE);
    }

    private void loadAll() {
        try {
            File f = getStoreFile();
            if (!f.exists()) {
                allStore = new AllStore();
                allStore.profile = new UserProfile();
                allStore.pets = new LinkedHashMap<>();
                saveAll();
                return;
            }
            AllStore read = mapper.readValue(f, AllStore.class);
            if (read == null) read = new AllStore();
            if (read.profile == null) read.profile = new UserProfile();
            if (read.pets == null) read.pets = new LinkedHashMap<>();
            allStore = read;
        } catch (Exception e) {
            allStore = new AllStore();
            allStore.profile = new UserProfile();
            allStore.pets = new LinkedHashMap<>();
        }
    }

    private void saveAll() {
        try {
            File f = getStoreFile();
            mapper.writeValue(f, allStore);
        } catch (Exception ignored) {
        }
    }

    private static String getExtOrPng(String name) {
        if (name == null) return ".png";
        String lower = name.toLowerCase();
        if (lower.endsWith(".png")) return ".png";
        if (lower.endsWith(".jpg")) return ".jpg";
        if (lower.endsWith(".jpeg")) return ".jpeg";
        return ".png";
    }

    private static ParsedReminder parseReminder(String text) {
        if (text == null) return null;
        Matcher m = AFTER_PATTERN.matcher(text);
        if (!m.find()) return null;

        long n;
        try {
            n = Long.parseLong(m.group(1));
        } catch (Exception e) {
            return null;
        }

        String unit = m.group(2);
        long millis;
        if (unit == null) return null;
        unit = unit.toLowerCase();

        if (unit.contains("秒")) millis = n * 1000L;
        else if (unit.contains("分钟") || unit.equals("min") || unit.equals("m")) millis = n * 60_000L;
        else if (unit.contains("小时") || unit.equals("h")) millis = n * 3_600_000L;
        else if (unit.contains("天") || unit.equals("d")) millis = n * 86_400_000L;
        else return null;

        // 尝试提取“做什么”
        String task = text.substring(m.end()).trim();
        task = task.replaceFirst("^(后)?(提醒)(我)?(做)?", "").trim();
        if (task.isBlank()) task = "去做一件事";

        ParsedReminder pr = new ParsedReminder();
        pr.afterMillis = Math.max(0, millis);
        pr.taskText = task;
        return pr;
    }

    private static String humanizeDuration(long millis) {
        long sec = Math.max(0, millis / 1000L);
        if (sec < 60) return sec + "秒";
        long min = sec / 60;
        if (min < 60) return min + "分钟";
        long h = min / 60;
        if (h < 24) return h + "小时";
        long d = h / 24;
        return d + "天";
    }

    // ===== data models =====

    public static final class AllStore {
        public UserProfile profile = new UserProfile();
        public Map<String, PetStore> pets = new LinkedHashMap<>();
    }

    public static final class UserProfile {
        public String nickname = "";
        public String avatarFile = "";
    }

    public static final class PetStore {
        public List<TodoItemData> todos = new ArrayList<>();
        public List<Reminder> reminders = new ArrayList<>();
    }

    public static final class TodoItemData {
        public String id;
        public String text;
        public boolean done;
        public long createdAt;
        public Long dueAt;
    }

    public static final class Reminder {
        public String id;
        public String text;
        public long triggerAt;
        public boolean fired;
    }

    public static final class ChatMessage {
        public boolean fromUser;
        public String text;

        public ChatMessage() {
        }

        public ChatMessage(boolean fromUser, String text) {
            this.fromUser = fromUser;
            this.text = text;
        }
    }

    private static final class ParsedReminder {
        long afterMillis;
        String taskText;
    }

    // ===== UI helper =====

    public static final class TodoItem {
        @JsonIgnore
        public String id;

        @JsonIgnore
        private final javafx.beans.property.SimpleStringProperty text = new javafx.beans.property.SimpleStringProperty();

        @JsonIgnore
        private final javafx.beans.property.SimpleStringProperty dueText = new javafx.beans.property.SimpleStringProperty();

        @JsonIgnore
        private final javafx.beans.property.SimpleStringProperty doneText = new javafx.beans.property.SimpleStringProperty();

        public static TodoItem from(TodoItemData d) {
            TodoItem t = new TodoItem();
            t.id = d.id;
            t.text.set(d.text == null ? "" : d.text);
            if (d.dueAt != null) {
                t.dueText.set(TIME_FMT.format(Instant.ofEpochMilli(d.dueAt)));
            } else {
                t.dueText.set("");
            }
            t.doneText.set(d.done ? "已完成" : "未完成");
            return t;
        }

        public javafx.beans.property.SimpleStringProperty textProperty() {
            return text;
        }

        public String getText() {
            return text.get();
        }

        public javafx.beans.property.SimpleStringProperty dueTextProperty() {
            return dueText;
        }

        public javafx.beans.property.SimpleStringProperty doneTextProperty() {
            return doneText;
        }
    }

    // ===== agent models =====

    public static final class AgentConfig {
        public boolean enabled = false;
        public String baseUrl = "https://api.deepseek.com";
        public String model = "deepseek-chat";
        public String apiKey = "";
        public String systemPrompt = "";

        public int maxSteps = 3;
        public int historyTurns = 8;
        public boolean debug = false;
        
        // TLS/SSL 配置
        public boolean trustAllCerts = false;  // 开发环境可开启，生产环境禁止
        public String tlsProtocols = "TLSv1.2,TLSv1.3";  // 可指定协议版本
        public boolean forceHttp1 = false;  // 强制 HTTP/1.1（避免 ALPN/TLS 兼容问题）
        public String tlsCiphers = "";  // 自定义密码套件（可选）
        public boolean useConscrypt = true;  // 使用 Conscrypt(OpenSSL TLS)

        // 代理配置（HTTP/HTTPS）
        public boolean useSystemProxy = false;
        public String proxyHost = "";
        public int proxyPort = 0;

        public void sanitize() {
            if (baseUrl == null) baseUrl = "";
            if (model == null) model = "";
            if (apiKey == null) apiKey = "";
            if (systemPrompt == null) systemPrompt = "";
            if (tlsProtocols == null) tlsProtocols = "TLSv1.2,TLSv1.3";
            if (tlsCiphers == null) tlsCiphers = "";
            if (proxyHost == null) proxyHost = "";
            if (proxyPort < 0) proxyPort = 0;

            // 强制启用 Conscrypt
            useConscrypt = true;

            if (maxSteps < 1) maxSteps = 1;
            if (maxSteps > 6) maxSteps = 6;
            if (historyTurns < 0) historyTurns = 0;
            if (historyTurns > 20) historyTurns = 20;
        }
    }

    public static final class AgentToolCall {
        public String tool;
        public Map<String, Object> args;

        public void sanitize() {
            if (tool == null) tool = "";
            if (args == null) args = new LinkedHashMap<>();
        }
    }

    public static final class AgentResponse {
        public List<AgentToolCall> tool_calls;
        public String final_answer;

        public void sanitize() {
            if (tool_calls == null) tool_calls = new ArrayList<>();
            for (AgentToolCall c : tool_calls) {
                if (c != null) c.sanitize();
            }
            if (final_answer == null) final_answer = "";
        }
    }

    public static final class PluginConfig {
        public int version = 1;
        public AgentConfig agent;
        public UserProfile profile;

        public void sanitize() {
            if (agent == null) agent = new AgentConfig();
            agent.sanitize();
            if (profile == null) profile = new UserProfile();
            if (profile.nickname == null) profile.nickname = "";
            if (profile.avatarFile == null) profile.avatarFile = "";
        }
    }

    private static final class AgentCallResult {
        int statusCode;
        String rawBody;
        String rawContent;
        AgentResponse response;
    }

    private static final class AgentOutcome {
        boolean handled;
        String reply;
    }
}
