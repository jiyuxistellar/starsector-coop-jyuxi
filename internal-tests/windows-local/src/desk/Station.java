package desk;

import coop.presence.Flight;
import java.awt.*;
import java.nio.file.*;
import java.util.List;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.util.concurrent.*;
import java.io.IOException;

/** Manual local control surface. Only opens the original launcher at the player's request. */
public final class Station {
    final Local files;
    final JFrame frame=new JFrame("星际共航  ·  内部诊断");
    final JPanel card=new JPanel();
    final JLabel title=new JLabel(),h=new JLabel(),g=new JLabel(),folder=new JLabel(),space=new JLabel();
    final JTextArea notice=new JTextArea(4,62);
    final JComboBox<String> mode=new JComboBox<>(new String[]{"原版  V","争霸  D"});
    final JCheckBox single=new JCheckBox("添加单敌试航入口（仅原版新局）");
    final JButton begin=button("开始本次测试"), mark=button("标记刚才的问题"),stop=button("停止记录"),
        host=button("打开 H 房主启动器"),guest=button("打开 G1 客机启动器"),export=button("一键导出本次诊断"),folderButton=button("打开导出目录");
    volatile Path session;
    volatile boolean busy;
    final ExecutorService jobs=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"local-desk");t.setDaemon(true);return t;});
    static JButton button(String name){JButton b=new JButton(name);b.setFocusPainted(false);b.setMargin(new Insets(7,12,7,12));return b;}
    static JLabel label(String s,int size,int weight){JLabel l=new JLabel(s);l.setFont(l.getFont().deriveFont(weight,(float)size));return l;}
    void row(Component... nodes){
        JPanel p=new JPanel(new FlowLayout(FlowLayout.LEFT,9,5));
        for(var c:nodes)p.add(c);
        card.add(p);
    }
    void show(String text){SwingUtilities.invokeLater(()->{notice.setText(text);notice.setCaretPosition(0);});}
    interface Job {void run()throws Exception;}
    void perform(String point,Job task){
        if(busy)return;
        busy=true;refresh();
        jobs.execute(()->{
            try{task.run();}
            catch(Exception|LinkageError e){
                Flight.caught(point,"SEE_LOCAL_CHECK",e);
                String message=e instanceof IOException && !(e instanceof FileSystemException)?e.getMessage():e.getClass().getSimpleName();
                show("操作未完成 · "+point+"\n"+message+"\n保留副本和会话，可随时导出已写入的记录。");
            }finally{busy=false;SwingUtilities.invokeLater(this::refresh);}
        });
    }
    void refresh(){
        boolean run=Local.active(session);
        host.setEnabled(run&&!busy);guest.setEnabled(run&&!busy);mark.setEnabled(run&&!busy);
        begin.setEnabled(!run&&!busy);stop.setEnabled(run&&!busy);
        mode.setEnabled(!run&&!busy);single.setEnabled(!run&&!busy&&mode.getSelectedIndex()==0);
        export.setEnabled(session!=null&&!busy);folderButton.setEnabled(!busy);
        title.setText((run?"记录中":"未记录")+"    "+(session==null?"未开始":session.getFileName())+"    构建 "+files.build);
        h.setText(Local.status(session,"H"));g.setText(Local.status(session,"G1"));
        folder.setText("记录位置    "+(session==null?files.sessions:session));
        space.setText("剩余 "+files.root.toFile().getUsableSpace()/1048576+" MiB");
    }
    void newTest(){
        boolean extra=single.isSelected();
        String variant=mode.getSelectedIndex()==0?"V":"D";
        if(JOptionPane.showConfirmDialog(frame,
           "仅在 "+variant+"/H 和 "+variant+"/G1 的独立游戏副本测试。请先正常退出上一轮游戏和启动器。\n"+
           "请先核实合法许可、两席测试目录与原档隔离。程序无法核实系统偏好是否共用，不能确认就取消。\n"+
           "仅在你点击打开对应启动器后安装本包模组，缺少启用清单时创建一份，已有文件不覆盖。\n"+
           "只记录本次模组业务，身份使用替代编号。报告保存在此电脑，不上传。可随时停止记录。\n"+
           "不含个人存档、截图、聊天、邀请内容和激活信息。继续吗？","开始本次测试",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
        perform("SESSION_CREATE",()->{
            files.checkKit();
            session=files.newSession(variant);
            if(extra)Files.createFile(session.resolve("single"));
            Flight.start(session,"launcher",files.build);
            if(!Flight.on())throw new IOException("本次启动器记录不可用。请检查可写空间后导出已有部分");
            Flight.log("SESSION","PROFILE","START","INFO",variant,"","","","","single",extra);
            show("按顺序打开 H、G1。各自在原启动器核对目录和模组，选择普通原生方式，新建本次战役。\n"+
                 (extra?"双方选“单敌试航”并确认。H 再核对本次两席的选择，条件不全就停止。":"未启用单敌附加入口。")+
                 "\n进入战斗前先看两席是否都在写入。只显示待核时请先导出。");
        });
    }
    void launch(String seat){
        perform("LAUNCH_"+seat,()->{
            if(!System.getProperty("os.name","").startsWith("Windows"))throw new IOException("仅适用于 Windows");
            show("正在核对 "+seat+" 的独立副本和模组摘要。");
            Flight.log("SESSION","SEAT_PREPARE","BEFORE","INFO",seat,"","","","");
            boolean extra=Files.isRegularFile(session.resolve("single"),LinkOption.NOFOLLOW_LINKS);
            Path home=files.prepare(session,seat,extra);
            Process process=files.launcher(session,home,seat).start();
            Flight.log("SESSION","BROWSER_START","RETURN","INFO",seat,"","","","");
            String test=session.getFileName().toString();
            process.onExit().thenAccept(p->{
                if(session==null||!test.equals(session.getFileName().toString()))return;
                int rc=p.exitValue();
                Flight.log("SESSION","BROWSER_EXIT","RETURN",rc==0?"INFO":"FAIL",seat,"","","","code",rc);
                if(rc!=0)show(seat+" 启动器已退出。请检查游戏自带的 Java 17、目录和启动器自检，保留本次记录。");
            });
            show("已请求打开 "+seat+" 的原启动器，目录应为 "+home+"。\n只在正常页面手动启动。若页面已打开，请切回对应页面。\n写入与联机状态分开显示，未见心跳时不能认定游戏已启动。");
        });
    }
    void openFolder(){try{Desktop.getDesktop().open(files.reports.toFile());}catch(Exception ignored){}}
    Station(Local local)throws IOException{
        files=local;session=files.newest();
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new java.awt.event.WindowAdapter(){
            public void windowClosing(java.awt.event.WindowEvent e){
                if(busy){show("正在核验或导出，完成后即可关闭。");return;}
                if(Local.active(session)){
                    int choice=JOptionPane.showConfirmDialog(frame,
                        "关闭窗口不会终止游戏。要同时停止本次记录吗？\n选“否”可稍后重开本窗口继续本次测试。",
                        "退出诊断窗口",JOptionPane.YES_NO_CANCEL_OPTION);
                    if(choice!=JOptionPane.YES_OPTION&&choice!=JOptionPane.NO_OPTION)return;
                    if(choice==JOptionPane.YES_OPTION)try{Local.stop(session);}
                    catch(Exception problem){show("停止标记写入失败，未确认停止。");return;}
                }
                Flight.finish();frame.dispose();System.exit(0);
            }
        });
        card.setLayout(new BoxLayout(card,BoxLayout.Y_AXIS));card.setBorder(new EmptyBorder(14,16,13,16));
        row(label("星际共航    /    双席诊断 R2",22,Font.BOLD),space);
        row(title);
        row(mode,single,begin);
        row(host,guest,stop);
        row(label("H    房主",15,Font.BOLD),h);row(label("G1  客机",15,Font.BOLD),g);
        row(label("战前核对两席写入和实载状态。待核时先导出，未观测到的事件保持未知。",14,Font.BOLD));
        row(new JLabel("原生点击和实际扣费可能缺证。保留席位、动作和大致时间，异常即导出，不重复办理。"));
        row(mark,export,folderButton);
        row(folder);
        notice.setEditable(false);notice.setLineWrap(true);notice.setWrapStyleWord(true);
        notice.setBorder(new EmptyBorder(10,10,10,10));notice.setBackground(new Color(228,241,246));
        row(notice);frame.add(new JScrollPane(card));
        begin.addActionListener(e->newTest());
        mode.addActionListener(e->{if(mode.getSelectedIndex()==1)single.setSelected(false);refresh();});
        host.addActionListener(e->launch("H"));guest.addActionListener(e->launch("G1"));
        stop.addActionListener(e->perform("STOP",()->{
            Local.stop(session);Flight.finish();show("已停止本次记录，等待两席收尾后可以导出。不会退出或保存游戏。");
        }));
        mark.addActionListener(e->{
            if(!Flight.on()){show("启动器记录未就绪，可先导出已有内容。");return;}
            Flight.log("MARK","USER_MARK","BUTTON","INFO","RECENT","","","","");show("已提交标记。未标记的关键事件也会记录。");
        });
        folderButton.addActionListener(e->openFolder());
        export.addActionListener(e->{
            if(JOptionPane.showConfirmDialog(frame,"仅导出本次 H、G1 与诊断窗口的结构化事件、版本与规则。\n"+
                "不收存档、截图和原始控制台。运行中仅导出已完整落盘的部分。\n生成本地 ZIP 并打开文件夹。",
                "导出范围预览",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
            perform("EXPORT",()->{
                show("正在整理本次已写入的事件。");
                String[] z=files.export(session);
                show((z[0].equals("COMPLETE")?"文件集完整，业务结果须另核":"部分证据，先查 04 完整性与盲区")+"\n"+z[1]+"\nSHA-256  "+z[2]);
                openFolder();
            });
        });
        if(session!=null&&Local.active(session)){
            mode.setSelectedIndex(Local.variant(session).equals("V")?0:1);
            single.setSelected(Files.isRegularFile(session.resolve("single"),LinkOption.NOFOLLOW_LINKS));
            Flight.start(session,"launcher",files.build);
        }
        show(session==null?"先在 V/H 和 V/G1 分别放置自己的 RC8 测试副本，首次选原版并勾选单敌试航入口。请勿使用个人游戏目录。":"已找回最近一次测试。全退冷读请沿用本次编号。不需要游戏在线即可导出。");
        refresh();frame.setSize(838,598);frame.setLocationRelativeTo(null);frame.setVisible(true);
        new Timer(1000,e->refresh()).start();
    }
    public static void main(String[] args){
        SwingUtilities.invokeLater(()->{
            try{UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());}catch(Exception ignored){}
            try{new Station(new Local(Path.of(""),coop.build.CoopBuildInfo.GIT_COMMIT));}
            catch(Exception|LinkageError ex){JOptionPane.showMessageDialog(null,"无法打开内部诊断。确认已解压完整安装包且目录可写。\n"+ex.getClass().getSimpleName());}
        });
    }
}
