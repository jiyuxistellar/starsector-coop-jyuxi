package coop.launcher;

import javax.swing.*;
import java.awt.*;

/** Plain, selectable test-build notice between the title and campaign role buttons. */
final class CoopTestingNoticePanel extends JPanel {
    private JTextArea notice;
    static final String TEXT="准备好与星海重逢。整理你的航行配置。下一次远航从这里开始。群星之间，不再独自远航。\n"
            +"本模组并非售卖模组。如果遇到了有人售卖给你的话，看到此文字请去找他退款。\n"
            +"本模组还在持续开发中，敬请期待。";
    CoopTestingNoticePanel() {
        super(new BorderLayout());
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(8,0,0,0));
        JTextArea text=new JTextArea(TEXT,4,0);
        notice=text;
        text.setName("testingNotice");
        text.setFont(UIManager.getFont("Label.font"));
        text.setForeground(CoopTheme.MUTED);
        text.setOpaque(false);text.setBorder(null);
        text.setEditable(false);text.setLineWrap(true);text.setWrapStyleWord(true);
        add(text,BorderLayout.CENTER);
    }
    @Override public Dimension getPreferredSize(){
        if(notice==null)return super.getPreferredSize();
        int width=getWidth()>0?getWidth():com.formdev.flatlaf.util.UIScale.scale(776);
        var insets=getInsets();var view=notice.getUI().getRootView(notice);
        view.setSize(Math.max(1,width-insets.left-insets.right),Integer.MAX_VALUE);
        int height=Math.max(notice.getFontMetrics(notice.getFont()).getHeight()*4,
                (int)Math.ceil(view.getPreferredSpan(javax.swing.text.View.Y_AXIS)));
        return new Dimension(width,height+insets.top+insets.bottom);
    }
}
