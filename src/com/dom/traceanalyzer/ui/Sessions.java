package com.dom.traceanalyzer.ui;

import com.dom.traceanalyzer.kernel.Session;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.*;

/** The sessions down the left, busiest first, under one entry for all of them. */
final class Sessions extends JList<Sessions.Entry> {
    /** No session means all of them. */
    record Entry(Session session, long elapsed) { }

    private static final int HIGH = 76;
    private Units units = Units.FIT;
    private boolean filling;

    Sessions(Consumer<Session> chosen) {
        setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        setFixedCellHeight(HIGH);
        setOpaque(false);
        setBorder(Ui.pad(0, 12, 12, 13));
        setCellRenderer(new Renderer());
        getAccessibleContext().setAccessibleName("Sessions");
        addListSelectionListener(event -> {
            if (!filling && !event.getValueIsAdjusting() && getSelectedValue() != null) chosen.accept(getSelectedValue().session);
        });
    }

    void show(List<Session> sessions, Units units) {
        this.units = units;
        List<Entry> entries = new ArrayList<>();
        for (Session session : sessions) entries.add(new Entry(session, session.total().elapsed));
        entries.sort(Comparator.comparingLong(Entry::elapsed).reversed());
        entries.add(0, new Entry(null, 0));
        filling = true;
        setListData(entries.toArray(Entry[]::new));
        setSelectedIndex(0);
        filling = false;
    }

    /** Marks the session on show, or all of them for null, without choosing it again. */
    void mark(Session session) {
        filling = true;
        for (int i = 0; i < getModel().getSize(); i++) if (getModel().getElementAt(i).session == session) setSelectedIndex(i);
        filling = false;
    }

    void setUnits(Units units) {
        this.units = units;
        repaint();
    }

    @Override public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    /** "Session 241, 12990" where the trace says, otherwise the file. */
    static String name(Session session) {
        return session.sessionId.isEmpty() ? session.name() : "Session " + session.sessionId.replace(".", ", ");
    }

    /** Just enough to tell sessions apart beside a chart. */
    static String brief(Session session) {
        String file = session.name().replaceFirst("\\.trc$", "").replaceFirst("^.*_ora_", "");
        return session.sessionId.isEmpty() ? file : file + " \u00b7 " + session.sessionId.replaceFirst("\\..*", "");
    }

    static String files(Session session) {
        return session.files.size() == 1 ? "" : session.files.size() + " files";
    }

    private final class Renderer extends JComponent implements ListCellRenderer<Entry> {
        private Entry entry;
        private boolean selected, focused;

        @Override public Component getListCellRendererComponent(JList<? extends Entry> list, Entry value, int index, boolean selected, boolean focused) {
            entry = value;
            this.selected = selected;
            this.focused = focused && list.isFocusOwner();
            getAccessibleContext().setAccessibleName(value.session == null ? "All sessions" : name(value.session));
            return this;
        }

        @Override public javax.accessibility.AccessibleContext getAccessibleContext() {
            if (accessibleContext == null) accessibleContext = new AccessibleJComponent() { };
            return accessibleContext;
        }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = Ui.smooth(graphics);
            Theme.Palette p = Theme.now();
            Shape shape = new RoundRectangle2D.Float(.5f, 1.5f, getWidth() - 1f, getHeight() - 4f, 8, 8);
            if (selected) {
                g.setColor(p.selection());
                g.fill(shape);
            }
            if (focused) {
                g.setColor(p.accent());
                g.draw(shape);
            }
            int x = 10, room = getWidth() - 20;
            Session session = entry.session;
            line(g, session == null ? "All sessions" : name(session), Ui.font(0, Font.BOLD), p.text(), x, session == null ? 31 : 22, room);
            if (session == null) line(g, "Everything together", Ui.font(-1, Font.PLAIN), p.muted(), x, 50, room);
            else {
                line(g, session.name(), Ui.mono(12), p.muted(), x, 41, room);
                int at = x;
                Font small = Ui.font(-1, Font.PLAIN);
                at += line(g, units.time(entry.elapsed), small, p.muted(), at, 60, room);
                if (session.errors > 0) {
                    at += line(g, " \u00b7 ", small, p.muted(), at, 60, room);
                    at += line(g, Units.count(session.errors) + " failed", small, p.bad(), at, 60, x + room - at);
                }
                String runs = " \u00b7 " + Units.count(session.executions.size()) + " runs", files = files(session).isEmpty() ? "" : " \u00b7 " + files(session);
                boolean both = g.getFontMetrics(small).stringWidth(runs + files) <= x + room - at;
                line(g, both ? runs + files : runs, small, p.muted(), at, 60, x + room - at);
            }
            g.dispose();
        }

        private int line(Graphics2D g, String text, Font face, Color colour, int x, int y, int room) {
            g.setFont(face);
            g.setColor(colour);
            FontMetrics metrics = g.getFontMetrics();
            if (room > 12) g.drawString(Ui.clip(text, metrics, room), x, y);
            return metrics.stringWidth(text);
        }
    }

    /** The most telling sessions to draw side by side: the busiest, kept in the order they were opened. */
    static List<Session> busiest(List<Session> sessions, int most) {
        Map<Session, Long> elapsed = new HashMap<>();
        for (Session session : sessions) elapsed.put(session, session.total().elapsed);
        long total = elapsed.values().stream().mapToLong(Long::longValue).sum();
        List<Session> top = sessions.stream().filter(session -> elapsed.get(session) * 300 >= total)
            .sorted(Comparator.comparingLong((Session session) -> elapsed.get(session)).reversed()).limit(most).toList();
        return sessions.stream().filter(top::contains).toList();
    }
}
