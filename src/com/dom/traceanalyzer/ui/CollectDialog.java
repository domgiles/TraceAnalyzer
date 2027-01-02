package com.dom.traceanalyzer.ui;

import com.dom.traceanalyzer.collect.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Collects a trace from a running database: connect, choose what to trace, let it run, and open what it recorded. Everything that talks to the
 * database happens on one thread of its own, in order.
 */
final class CollectDialog extends JDialog {
    interface Connector { Collector connect(Database database, String password) throws Exception; }
    enum Step { CONNECT, EDIT, CHECK, CHOOSE, RUN, LEAVE, STUCK, FETCH }
    private enum How { SESSIONS, APPLICATION, CLIENT }

    private static final int POOL = 4, LOOK = 3;
    private static final Dimension SMALL = new Dimension(560, 0), LARGE = new Dimension(1060, 720);

    private final Databases databases;
    private final Path traces;
    private final Connector connector;
    private final Consumer<Path> opened;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "collect");
        thread.setDaemon(true);
        return thread;
    });

    private Step step;
    /** Goes up with each step, so an answer meant for an earlier one is ignored. */
    private int turn;
    private javax.swing.Timer timer;
    private boolean closing;

    private Database database;
    private Collector collector;
    private Collector.Access access;

    // What's been chosen so far, kept when going back.
    private How how = How.SESSIONS;
    private final Map<String, Running> known = new LinkedHashMap<>();
    private final Set<String> shown = new HashSet<>();
    private final SessionTable sessions = new SessionTable(this::pickedChanged);
    private String service, module = "", client = "";
    private final JCheckBox idle = check("Idle ones too", false), binds = check("Bind values", true), plans = check("A plan for every execution", false);
    private final JTextField find = new JTextField(20);
    private final JComboBox<Minutes> minutes = new JComboBox<>(new Minutes[] {new Minutes(1), new Minutes(5), new Minutes(10), new Minutes(30), new Minutes(0)});

    private Target target;
    private long began, ends;
    private volatile boolean cancelled;

    // The parts of the step on show that change while it is, or that tests press.
    private Ui.Note problem;
    private JComponent middle;
    private Ui.Text summary;
    private JPanel hint;
    private Ui.Button go, stop;
    JComboBox<Database> choice;
    final JTextField name = new JTextField(), connect = new JTextField(), user = new JTextField();
    final JPasswordField password = new JPasswordField();
    final JCheckBox save = check("Save the password as well", false);

    private record Minutes(int count) {
        @Override public String toString() { return count == 0 ? "I\u2019ll stop it myself" : count == 1 ? "1 minute" : count + " minutes"; }
    }

    /** @param traces where a folder is made for each trace collected */
    CollectDialog(Window owner, Databases databases, Path traces, Connector connector, Consumer<Path> opened) {
        super(owner, "Collect a trace", ModalityType.APPLICATION_MODAL);
        this.databases = databases;
        this.traces = traces;
        this.connector = connector;
        this.opened = opened;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() { @Override public void windowClosing(WindowEvent event) { leave(); } });
        getRootPane().registerKeyboardAction(event -> leave(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        Theme.decorate(this);

        minutes.setSelectedIndex(1);
        minutes.getAccessibleContext().setAccessibleName("Stop after");
        placeholder(name, "Order entry");
        placeholder(connect, "//host:1521/service");
        placeholder(user, "trace_user");
        placeholder(find, "Find a user, program or SQL");
        find.getAccessibleContext().setAccessibleName("Find a session");
        onChange(find, () -> { shown.clear(); fillList(); });
        idle.addActionListener(event -> { shown.clear(); fillList(); });
        String unread = null;
        try { databases.load(); }
        catch (IOException e) { unread = e.getMessage(); }
        if (databases.list().isEmpty()) edit(null);
        else connect();
        if (unread != null) say(unread);
    }
    void open() {
        setLocationRelativeTo(getOwner());
        setVisible(true);
    }

    // -- Putting a step up ------------------------------------------------------

    private void show(Step wanted, String title, String detail, JComponent body, JComponent footer, boolean large, JButton main) {
        turn++;
        step = wanted;
        if (timer != null) timer.stop();
        timer = null;
        Ui.Surface header = new Ui.Surface(new BorderLayout(12, 0), () -> Theme.now().panel(), "b");
        header.setBorder(Ui.pad(12, 20, 13, 20));
        JPanel titles = Ui.clear(new GridLayout(2, 1, 0, 1));
        titles.add(Ui.text(title, 2, Font.BOLD));
        titles.add(Ui.muted(detail, -1));
        header.add(new JLabel(new Ui.Mark(30)), BorderLayout.WEST);
        header.add(titles, BorderLayout.CENTER);
        int at = switch (wanted) { case CONNECT, CHECK -> 0; case CHOOSE -> 1; case RUN -> 2; case FETCH -> 3; default -> -1; };
        if (at >= 0) header.add(new Progress(at), BorderLayout.EAST);
        footer.setBorder(Ui.pad(12, 20, 12, 20));
        Ui.Surface base = new Ui.Surface(new BorderLayout(), () -> Theme.now().panel(), "t");
        base.add(footer, BorderLayout.CENTER);
        body.setBorder(Ui.pad(18, 20, 18, 20));
        Ui.Surface content = new Ui.Surface(new BorderLayout(), () -> Theme.now().panel(), "");
        content.add(header, BorderLayout.NORTH);
        content.add(body, BorderLayout.CENTER);
        content.add(base, BorderLayout.SOUTH);
        Point centre = isShowing() ? new Point(getX() + getWidth() / 2, getY() + getHeight() / 2) : null;
        setContentPane(content);
        getRootPane().setDefaultButton(main);
        fit(large);
        setResizable(large);
        if (centre != null) setLocation(centre.x - getWidth() / 2, Math.max(30, centre.y - getHeight() / 2));
    }
    /** Small steps are as tall as they need to be. */
    private void fit(boolean large) {
        Container content = getContentPane();
        content.setPreferredSize(null);
        if (large) {
            Rectangle area = GraphicsEnvironment.isHeadless() ? new Rectangle(LARGE) : GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            content.setPreferredSize(new Dimension(Math.min(LARGE.width, area.width - 20), Math.min(LARGE.height, area.height - 60)));
            pack();
            return;
        }
        content.setPreferredSize(new Dimension(SMALL.width, 300));
        pack();
        for (int i = 0; i < 2; i++) { // Wrapped text knows its height once it has a width.
            settle(content);
            content.setPreferredSize(null);
            content.setPreferredSize(new Dimension(SMALL.width, content.getPreferredSize().height));
            pack();
        }
    }
    private static void settle(Container container) {
        container.invalidate();
        container.doLayout();
        for (Component child : container.getComponents()) if (child instanceof Container inner) settle(inner);
    }
    private static JPanel footer(JComponent left, JComponent... right) {
        JPanel footer = Ui.clear(new BorderLayout(16, 0));
        if (left != null) footer.add(left, BorderLayout.WEST);
        footer.add(Ui.row(8, right), BorderLayout.EAST);
        return footer;
    }
    private static Ui.Button button(String text, Ui.Kind kind, Runnable action) {
        return new Ui.Button(text, null, kind, action);
    }
    private static JCheckBox check(String text, boolean on) {
        JCheckBox box = new JCheckBox(text, on);
        box.setOpaque(false);
        return box;
    }
    private static void placeholder(JTextField field, String text) {
        field.putClientProperty("JTextField.placeholderText", text);
    }
    private static void onChange(JTextField field, Runnable action) {
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { action.run(); }
            @Override public void removeUpdate(DocumentEvent event) { action.run(); }
            @Override public void changedUpdate(DocumentEvent event) { }
        });
    }
    private static JPanel field(String title, JComponent input) {
        JPanel field = Ui.clear(new BorderLayout(0, 5));
        JLabel label = Ui.text(title, 0, Font.BOLD);
        label.setLabelFor(input);
        input.setPreferredSize(new Dimension(120, 32));
        field.add(label, BorderLayout.NORTH);
        field.add(input, BorderLayout.CENTER);
        return field;
    }
    private static JPanel pair(JComponent left, JComponent right) {
        JPanel pair = Ui.clear(new GridLayout(1, 2, 14, 0));
        pair.add(left);
        pair.add(right);
        return pair;
    }
    /** A box with a heading, some text, and maybe a button. */
    private static JPanel box(String heading, String text, JComponent action) {
        Ui.Card box = new Ui.Card(new BorderLayout(14, 8));
        JPanel words = Ui.clear(new BorderLayout(0, 3));
        words.add(Ui.text(heading, 0, Font.BOLD), BorderLayout.NORTH);
        words.add(Ui.note(text), BorderLayout.CENTER);
        box.add(words, BorderLayout.CENTER);
        if (action != null) {
            JPanel side = Ui.clear(new GridBagLayout());
            side.add(action);
            box.add(side, BorderLayout.EAST);
        }
        return box;
    }
    private Ui.Note problem() {
        problem = new Ui.Note("", () -> Theme.now().bad());
        problem.setVisible(false);
        return problem;
    }
    private void say(String text) {
        problem.setText(text == null ? "" : text);
        problem.setVisible(text != null);
        if (step == Step.CONNECT || step == Step.EDIT || step == Step.CHECK) fit(false);
        else getContentPane().validate();
    }

    /** Where this has got to, across the top. */
    private static final class Progress extends Ui.Drawn {
        private static final String[] NAMES = {"Connect", "Choose", "Trace", "Open"};
        private final int at;
        Progress(int at) {
            this.at = at;
            getAccessibleContext().setAccessibleName("Step " + (at + 1) + " of 4, " + NAMES[at]);
        }
        private Font face(int i) { return Ui.font(-1, i == at ? Font.BOLD : Font.PLAIN); }
        @Override public Dimension getPreferredSize() {
            int width = 0;
            for (int i = 0; i < NAMES.length; i++) width += getFontMetrics(face(i)).stringWidth(NAMES[i]) + (i > 0 ? 16 : 0);
            return new Dimension(width, 30);
        }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = Ui.smooth(graphics);
            int x = 0, base = getHeight() / 2 + 5;
            for (int i = 0; i < NAMES.length; i++) {
                g.setFont(face(i));
                g.setColor(i == at ? Theme.now().text() : Theme.now().muted());
                g.drawString(NAMES[i], x, base);
                int wide = g.getFontMetrics().stringWidth(NAMES[i]);
                if (i == at) {
                    g.setColor(Theme.now().accent());
                    g.fillRect(x, base + 6, wide, 3);
                }
                x += wide + 16;
            }
            g.dispose();
        }
    }

    // -- Talking to the database ------------------------------------------------

    /** Does something in the background, then tells the step that asked, if it's still up. */
    private <T> void work(Callable<T> task, Consumer<T> then, Consumer<Exception> failed) {
        int asked = turn;
        worker.execute(() -> {
            T result = null;
            Exception failure = null;
            try { result = task.call(); }
            catch (Exception e) { failure = e; }
            T value = result;
            Exception problem = failure;
            SwingUtilities.invokeLater(() -> {
                if (asked != turn || closing) return;
                if (problem == null) then.accept(value);
                else failed.accept(problem);
            });
        });
    }
    static String describe(Throwable failure) {
        if (failure instanceof SQLException sql) {
            switch (sql.getErrorCode()) {
                case 1017: return "That username or password isn\u2019t right.";
                case 28000: return "That account is locked.";
                case 28001: return "That password has expired.";
                case 12514: return "The server\u2019s there, but it doesn\u2019t know that service. Check the end of the connect string.";
                case 12541, 17002, 12545, 12170, 17820, 17868: return "Nothing answered there. Check the host and port, and that the database is up.";
                default: break;
            }
        }
        String text = failure.getMessage();
        if (text == null || text.isBlank()) return failure.getClass().getSimpleName();
        // Oracle adds its call stack and a link to the manual.
        return text.lines().filter(line -> !line.isBlank() && !line.startsWith("ORA-06512") && !line.startsWith("https://")).findFirst().orElse(text).strip();
    }

    // -- Connecting -------------------------------------------------------------

    private void connect() {
        drop();
        choice = new JComboBox<>(databases.list().toArray(new Database[0]));
        choice.setRenderer(new DefaultListCellRenderer() {
            { putClientProperty("html.disable", Boolean.TRUE); }
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                Database each = (Database) value;
                return super.getListCellRendererComponent(list, each == null ? "" : each.name() + "  \u00b7  " + each.connect(), index, selected, focused);
            }
        });
        if (database != null) for (Database each : databases.list()) if (each.name().equals(database.name())) choice.setSelectedItem(each);
        choice.addActionListener(event -> fill());
        Ui.Column body = new Ui.Column(14);
        body.add(field("Database", choice));
        body.add(pair(field("Username", user), field("Password", password)));
        body.add(Ui.note("Connect to the same pluggable database as your application, or its sessions won\u2019t be listed."));
        body.add(problem());
        go = button("Connect", Ui.Kind.PRIMARY, this::signIn);
        show(Step.CONNECT, "Collect a trace", "Which database is it running on?", body,
            footer(Ui.row(4, button("Add a database\u2026", Ui.Kind.PLAIN, () -> edit(null)), button("Edit\u2026", Ui.Kind.TOOL, () -> edit((Database) choice.getSelectedItem()))),
                button("Cancel", Ui.Kind.TOOL, this::leave), go), false, go);
        fill();
    }
    private void fill() {
        Database chosen = (Database) choice.getSelectedItem();
        user.setText(chosen.user());
        password.setText(chosen.password() == null ? "" : chosen.password());
        say(null);
        (chosen.password() == null ? password : go).requestFocusInWindow();
    }
    void signIn() {
        Database chosen = (Database) choice.getSelectedItem();
        String who = user.getText().strip(), secret = new String(password.getPassword());
        if (who.isEmpty() || secret.isEmpty()) {
            say(who.isEmpty() ? "Enter the username to connect as." : "Enter the password.");
            (who.isEmpty() ? user : password).requestFocusInWindow();
            return;
        }
        database = new Database(chosen.name(), chosen.connect(), who, null);
        say(null);
        busy("Connecting\u2026");
        work(() -> {
            collector = connector.connect(database, secret);
            return collector.check();
        }, found -> {
            access = found;
            if (found.ready() && found.leftovers().isEmpty()) choose();
            else checks();
        }, e -> {
            drop();
            go.setText("Connect");
            go.setEnabled(true);
            say(describe(e));
        });
    }
    private void busy(String text) {
        go.setText(text);
        go.setEnabled(false);
    }
    /** Lets go of the connection, if there is one. */
    private void drop() {
        known.clear();
        shown.clear();
        sessions.picked().clear();
        worker.execute(() -> {
            if (collector != null) collector.close();
            collector = null;
        });
    }

    private void edit(Database was) {
        name.setText(was == null ? "" : was.name());
        connect.setText(was == null ? "" : was.connect());
        user.setText(was == null ? "" : was.user());
        password.setText(was == null || was.password() == null ? "" : was.password());
        save.setSelected(was != null && was.password() != null);
        Ui.Column body = new Ui.Column(14);
        body.add(field("Name", name));
        body.add(field("Connect string", connect));
        body.add(pair(field("Username", user), field("Password", password)));
        JPanel saving = Ui.clear(new BorderLayout(0, 3));
        Ui.Note about = Ui.note("It\u2019s scrambled, but anyone who can read your files could work it out. Leave this off and you\u2019ll be asked each time. env(NAME) reads it from an environment variable.");
        about.setBorder(Ui.pad(0, 24, 0, 0));
        saving.add(save, BorderLayout.NORTH);
        saving.add(about, BorderLayout.CENTER);
        body.add(saving);
        body.add(problem());
        go = button(was == null ? "Add database" : "Save", Ui.Kind.PRIMARY, () -> keep(was));
        boolean any = !databases.list().isEmpty();
        show(Step.EDIT, was == null ? "Add a database" : "Edit " + was.name(), "Saved in databases.xml", body, footer(was == null ? null : button("Remove", Ui.Kind.TOOL, () -> forget(was)),
            button("Cancel", Ui.Kind.TOOL, any ? this::connect : this::leave), go), false, go);
        name.requestFocusInWindow();
    }
    void keep(Database was) {
        String title = name.getText().strip(), secret = new String(password.getPassword());
        for (JTextField each : List.of(name, connect, user)) if (each.getText().isBlank()) {
            say(each == name ? "Give the database a name." : each == connect ? "Enter the connect string, such as //host:1521/service." : "Enter the username to connect as.");
            each.requestFocusInWindow();
            return;
        }
        if ((was == null || !was.name().equals(title)) && databases.list().stream().anyMatch(each -> each.name().equals(title))) {
            say("There\u2019s already a database called " + title + ".");
            return;
        }
        Database fresh = new Database(title, connect.getText().strip(), user.getText().strip(), save.isSelected() && !secret.isEmpty() ? secret : null);
        try {
            databases.put(fresh);
            if (was != null && !was.name().equals(title)) databases.remove(was);
        } catch (IOException e) {
            say("It couldn\u2019t be saved: " + e.getMessage());
            return;
        }
        database = fresh;
        connect();
        if (fresh.password() == null) password.setText(secret); // No need to type it twice.
    }
    private void forget(Database was) {
        try { databases.remove(was); }
        catch (IOException e) {
            say("It couldn\u2019t be removed: " + e.getMessage());
            return;
        }
        if (databases.list().isEmpty()) edit(null);
        else connect();
    }

    /** What this user can and can't do. Only shown when something's missing, or tracing was left on. */
    private void checks() {
        boolean ready = access.ready();
        Ui.Column body = new Ui.Column(12);
        List<String> grants = new ArrayList<>();
        for (Collector.Ability each : access.abilities()) {
            JPanel line = Ui.clear(new BorderLayout(10, 0)), words = Ui.clear(new BorderLayout(0, 1));
            Ui.Text mark = new Ui.Text(each.allowed() ? "\u2713" : "\u2715", () -> Ui.font(1, Font.BOLD), () -> each.allowed() ? Theme.now().ok() : Theme.now().bad());
            mark.setPreferredSize(new Dimension(16, 20));
            mark.setVerticalAlignment(SwingConstants.TOP);
            mark.getAccessibleContext().setAccessibleName(each.allowed() ? "Allowed" : "Not allowed");
            words.add(Ui.text(each.name(), 0, Font.BOLD), BorderLayout.NORTH);
            words.add(Ui.muted(each.how(), -1), BorderLayout.CENTER);
            line.add(mark, BorderLayout.WEST);
            line.add(words, BorderLayout.CENTER);
            body.add(line);
            grants.addAll(each.missing());
        }
        if (!grants.isEmpty()) {
            Ui.Card ask = new Ui.Card(new BorderLayout(0, 10));
            ask.add(Ui.text("Ask your DBA to run this", 0, Font.BOLD), BorderLayout.NORTH);
            ask.add(code(grants), BorderLayout.CENTER);
            ask.add(Ui.row(0, copy(grants)), BorderLayout.SOUTH);
            body.add(ask);
        }
        for (Collector.Leftover each : access.leftovers()) {
            JPanel place = Ui.clear(new BorderLayout());
            Ui.Button off = each.target() == null ? null : button("Switch it off", Ui.Kind.PLAIN, null);
            if (off != null) off.addActionListener(event -> {
                off.setEnabled(false);
                work(() -> { collector.switchOff(each); return true; }, done -> {
                    place.removeAll();
                    place.add(box("Switched off", each.what() + " isn\u2019t being traced any more.", null));
                    fit(false);
                }, e -> { off.setEnabled(true); say(describe(e)); });
            });
            place.add(box("Tracing was left on here", each.what() + ". " + (each.target() instanceof Target.Sessions ? "It carries on until the session disconnects."
                : "It carries on writing files until somebody stops it.") + (off == null ? " A DBA will have to do that." : " Check it isn\u2019t someone else\u2019s first."), off));
            body.add(place);
        }
        body.add(problem());
        go = ready ? button("Choose what to trace", Ui.Kind.PRIMARY, this::choose) : button("Check again", Ui.Kind.PRIMARY, this::again);
        show(Step.CHECK, ready ? "Connected" : "Something\u2019s missing", database.name(), body,
            footer(button("Back", Ui.Kind.TOOL, this::connect), button("Cancel", Ui.Kind.TOOL, this::leave), go), false, go);
    }
    private void again() {
        busy("Checking\u2026");
        work(() -> collector.check(), found -> {
            access = found;
            if (found.ready() && found.leftovers().isEmpty()) choose();
            else checks();
        }, e -> { go.setText("Check again"); go.setEnabled(true); say(describe(e)); });
    }
    private static JComponent code(List<String> lines) {
        JTextArea text = new JTextArea(String.join("\n", lines)) {
            @Override public void updateUI() { super.updateUI(); setFont(Ui.mono(12)); }
            @Override public Color getBackground() { return Theme.now().ground(); }
        };
        text.setEditable(false);
        text.setLineWrap(true);
        text.setBorder(Ui.pad(10, 12, 10, 12));
        return text;
    }
    private static Ui.Button copy(List<String> lines) {
        Ui.Button copy = new Ui.Button("Copy", new Ui.Glyph(Ui.Shape16.COPY), Ui.Kind.PLAIN, null);
        copy.addActionListener(event -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(String.join("\n", lines) + "\n"), null);
            copy.setText("Copied");
        });
        return copy;
    }

    // -- Choosing ---------------------------------------------------------------

    private void choose() {
        ButtonGroup group = new ButtonGroup();
        JPanel ways = Ui.clear(null);
        ways.setLayout(new BoxLayout(ways, BoxLayout.LINE_AXIS));
        String[] names = {"Sessions", "A whole application", "One user"};
        for (How each : How.values()) {
            Ui.Segment segment = new Ui.Segment(names[each.ordinal()], group, () -> { how = each; way(); });
            segment.setSelected(each == how);
            ways.add(segment);
        }
        JPanel top = Ui.clear(new BorderLayout(12, 0));
        top.add(ways, BorderLayout.WEST);
        JPanel filters = Ui.row(12, find, idle);
        filters.setName("filters");
        find.setMaximumSize(new Dimension(260, 32));
        top.add(filters, BorderLayout.EAST);

        middle = Ui.clear(new BorderLayout(0, 12));
        JPanel left = Ui.clear(new BorderLayout(0, 14));
        left.add(top, BorderLayout.NORTH);
        left.add(middle, BorderLayout.CENTER);
        left.add(problem(), BorderLayout.SOUTH);

        Ui.Column options = new Ui.Column(4);
        options.add(Ui.text("What to record", 0, Font.BOLD));
        JCheckBox waits = check("Waits", true);
        waits.setEnabled(false);
        option(options, waits, "Always on. Without them you can\u2019t see where the time went.");
        option(options, binds, "The real values used, which could be customer names or account numbers.");
        option(options, plans, "Much bigger files. You normally get the first one.");
        options.add(field("Stop after", minutes));
        if (!access.limit().isEmpty()) {
            Ui.Note limit = Ui.note("This database also stops each session\u2019s trace at " + limit(access.limit()) + " (max_dump_file_size).");
            limit.setBorder(Ui.pad(8, 0, 0, 0));
            options.add(limit);
        }
        Ui.Surface right = new Ui.Surface(new BorderLayout(), () -> Theme.now().panel(), "l");
        right.setBorder(Ui.pad(0, 18, 0, 0));
        right.setPreferredSize(new Dimension(262, 100));
        right.add(options, BorderLayout.NORTH);

        JPanel body = Ui.clear(new BorderLayout(18, 0));
        body.add(left, BorderLayout.CENTER);
        body.add(right, BorderLayout.EAST);
        summary = Ui.muted("", 0);
        go = button("Start tracing", Ui.Kind.PRIMARY, this::start);
        show(Step.CHOOSE, "What do you want to trace?", database.name() + " \u00b7 " + access.version().replaceFirst(" - .*$", ""), body,
            footer(Ui.row(12, button("Back", Ui.Kind.TOOL, this::connect), summary), button("Cancel", Ui.Kind.TOOL, this::leave), go), true, go);
        way();
        timer = new javax.swing.Timer(LOOK * 1000, event -> look());
        look();
    }
    private static void option(Ui.Column options, JCheckBox box, String about) {
        Ui.Note note = Ui.note(about);
        note.setBorder(Ui.pad(0, 24, 8, 0));
        options.add(box);
        options.add(note);
    }
    /** Oracle gives this as 32M, 1G or a number of 512-byte blocks. */
    static String limit(String value) {
        String text = value.strip().toUpperCase(Locale.ROOT);
        if (text.matches("\\d+[KMG]")) return text.substring(0, text.length() - 1) + " " + text.charAt(text.length() - 1) + "B";
        if (!text.matches("\\d{1,15}")) return value;
        long bytes = Long.parseLong(text) * 512;
        return bytes >= 1 << 20 ? Units.count(bytes / 1048576d) + " MB" : Units.count(bytes / 1024d) + " KB";
    }
    /** Asks again who's there, one question at a time. */
    private void look() {
        if (timer != null) timer.stop();
        work(() -> collector.sessions(), found -> {
            Set<String> there = new HashSet<>();
            boolean first = known.isEmpty();
            // Busy ones come first to begin with. After that they stay where they are, so nothing moves under the pointer.
            List<Running> order = new ArrayList<>(found);
            if (first) order.sort(Comparator.comparing(Running::idle).thenComparing(each -> each.idle() ? each.seconds() : -each.seconds()));
            for (Running each : order) {
                known.put(each.id(), each);
                there.add(each.id());
            }
            known.keySet().retainAll(there);
            sessions.picked().retainAll(there);
            say(null);
            if (how == How.SESSIONS) fillList();
            else if (first) way();
            else count();
            timer.restart();
        }, e -> {
            say("Lost touch with the database. " + describe(e));
            timer.restart();
        });
    }

    /** The part that depends on whether it's sessions, an application or a user. */
    private void way() {
        middle.removeAll();
        boolean some = how == How.SESSIONS;
        find.setVisible(some);
        idle.setVisible(some);
        if (some) {
            JScrollPane scroll = Ui.scroll(sessions, () -> Theme.now().card());
            scroll.setColumnHeaderView(sessions.getTableHeader());
            JPanel frame = Ui.clear(new BorderLayout()); // A border of its own, which the scroll pane's look would replace.
            frame.setBorder(new javax.swing.border.AbstractBorder() {
                @Override public void paintBorder(Component c, Graphics g, int x, int y, int width, int height) { g.setColor(Theme.now().border()); g.drawRect(x, y, width - 1, height - 1); }
                @Override public Insets getBorderInsets(Component c) { return new Insets(1, 1, 1, 1); }
            });
            frame.add(scroll, BorderLayout.CENTER);
            hint = Ui.clear(new BorderLayout());
            middle.add(hint, BorderLayout.NORTH);
            middle.add(frame, BorderLayout.CENTER);
            fillList();
        } else middle.add(how == How.APPLICATION ? application() : client(), BorderLayout.NORTH);
        count();
        middle.revalidate();
        middle.repaint();
    }
    private JComponent application() {
        JComboBox<String> services = new JComboBox<>(), modules = new JComboBox<>();
        for (String each : new TreeSet<>(known.values().stream().map(Running::service).filter(each -> !each.isEmpty()).toList())) services.addItem(each);
        if (service == null || ((DefaultComboBoxModel<String>) services.getModel()).getIndexOf(service) < 0) service = busiest();
        services.setSelectedItem(service);
        Runnable refill = () -> {
            modules.removeAllItems();
            modules.addItem("Everything");
            for (String each : new TreeSet<>(known.values().stream().filter(one -> one.service().equals(service)).map(Running::module).filter(one -> !one.isEmpty()).toList())) modules.addItem(each);
        };
        refill.run();
        if (!module.isEmpty()) modules.setSelectedItem(module);
        module = modules.getSelectedIndex() <= 0 ? "" : (String) modules.getSelectedItem();
        services.addActionListener(event -> { service = (String) services.getSelectedItem(); refill.run(); });
        modules.addActionListener(event -> { module = modules.getSelectedIndex() <= 0 ? "" : (String) modules.getSelectedItem(); count(); });
        Ui.Column part = new Ui.Column(14);
        part.add(Ui.note("Best for a connection pool, where the work moves around between sessions. Sessions that connect after you start are traced too."));
        part.add(pair(field("Service", services), field("Module", modules)));
        hint = Ui.clear(new BorderLayout());
        part.add(hint);
        return part;
    }
    /** The service with the most sessions. */
    private String busiest() {
        Map<String, Integer> counts = new HashMap<>();
        for (Running each : known.values()) if (!each.service().isEmpty()) counts.merge(each.service(), 1, Integer::sum);
        return counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
    }
    private JComponent client() {
        JComboBox<String> clients = new JComboBox<>();
        for (String each : new TreeSet<>(known.values().stream().map(Running::client).filter(each -> !each.isEmpty()).toList())) clients.addItem(each);
        clients.setEditable(true);
        if (!client.isEmpty()) clients.setSelectedItem(client);
        client = Objects.toString(clients.getSelectedItem(), "");
        onChange((JTextField) clients.getEditor().getEditorComponent(), () -> {
            client = ((JTextField) clients.getEditor().getEditorComponent()).getText().strip();
            count();
        });
        Ui.Column part = new Ui.Column(14);
        part.add(Ui.note("Follows one person around a connection pool. Your application has to set a client identifier for this to work."));
        part.add(field("Client identifier", clients));
        hint = Ui.clear(new BorderLayout());
        part.add(hint);
        return part;
    }

    /** The sessions to choose from. One that goes idle stays until the filter changes. */
    private void fillList() {
        if (step != Step.CHOOSE || how != How.SESSIONS) return;
        String text = find.getText().strip().toLowerCase(Locale.ROOT);
        List<Running> rows = new ArrayList<>();
        for (Running each : known.values()) {
            if (each.idle() && !idle.isSelected() && !shown.contains(each.id()) && !sessions.picked().contains(each.id())) continue;
            if (!text.isEmpty() && !String.join(" ", each.user(), each.program(), each.module(), each.machine(), each.sql(), each.id(), each.doing()).toLowerCase(Locale.ROOT).contains(text)) continue;
            shown.add(each.id());
            rows.add(each);
        }
        sessions.show(rows);
        count();
    }
    private void pickedChanged() {
        if (step == Step.CHOOSE) count();
    }
    private List<Running> covered() {
        Target wanted = wanted();
        return wanted == null ? List.of() : known.values().stream().filter(wanted::covers).toList();
    }
    private Target wanted() {
        return switch (how) {
            case SESSIONS -> sessions.picked().isEmpty() ? null : new Target.Sessions(known.values().stream().filter(each -> sessions.picked().contains(each.id())).toList());
            case APPLICATION -> service == null ? null : new Target.Application(service, module);
            case CLIENT -> client.isEmpty() ? null : new Target.Client(client);
        };
    }
    /** What would be traced, and any advice about it. */
    private void count() {
        if (step != Step.CHOOSE || hint == null) return;
        List<Running> covered = covered();
        go.setEnabled(wanted() != null);
        int idlers = (int) known.values().stream().filter(Running::idle).count();
        summary.setText(how == How.SESSIONS && covered.isEmpty() ? known.isEmpty() ? "Nobody else is connected" : sessions.rows().isEmpty() && idlers > 0 && find.getText().isBlank()
            ? "Everyone\u2019s idle at the moment" : "Pick at least one session" : covered.size() + (covered.size() == 1 ? " session" : " sessions"));
        hint.removeAll();
        if (how == How.SESSIONS) {
            Running like = covered.stream().filter(each -> known.values().stream().filter(each::like).count() >= POOL && !each.service().isEmpty()).findFirst().orElse(null);
            if (like != null) hint.add(box("This looks like a connection pool", like.user() + " has " + known.values().stream().filter(like::like).count()
                + " sessions like it, and the work you\u2019re after could land on any of them.", button("Trace the whole application", Ui.Kind.PLAIN, () -> {
                    how = How.APPLICATION;
                    service = like.service();
                    module = "";
                    choose();
                })));
        } else {
            Set<String> users = new TreeSet<>();
            for (Running each : covered) users.add(each.user());
            hint.add(box(covered.size() == 1 ? "1 session matches at the moment" : covered.size() + " sessions match at the moment",
                covered.isEmpty() ? "You can still start. Anything that turns up will be traced." : "Signed in as " + String.join(", ", users) + ". Each session writes its own file, and they\u2019ll all open together.", null));
        }
        middle.revalidate();
        middle.repaint();
    }

    // -- Tracing ----------------------------------------------------------------

    private void start() {
        target = wanted();
        if (target == null) return;
        Collector.Options options = new Collector.Options(binds.isSelected(), plans.isSelected());
        int length = ((Minutes) minutes.getSelectedItem()).count;
        if (timer != null) timer.stop();
        busy("Starting\u2026");
        turn++; // An answer about who's there would be too late now.
        work(() -> { collector.start(target, options); return true; }, done -> {
            began = System.nanoTime();
            ends = length * 60L;
            run();
        }, e -> {
            go.setText("Start tracing");
            go.setEnabled(true);
            say(describe(e));
            timer.restart();
        });
    }
    private long running() {
        return (System.nanoTime() - began) / 1_000_000_000;
    }

    private void run() {
        Ui.Figure going = new Ui.Figure("Running for", null), left = new Ui.Figure(ends == 0 ? "Stops" : "Stops in", null), count = new Ui.Figure("Sessions", null);
        JPanel figures = Ui.clear(new GridLayout(1, 0, 20, 0));
        for (Ui.Figure each : List.of(going, left, count)) figures.add(each);
        JProgressBar bar = new JProgressBar(0, 1000);
        bar.setPreferredSize(new Dimension(100, 6));
        bar.setVisible(ends > 0);
        SessionTable live = new SessionTable(null);
        JScrollPane scroll = Ui.scroll(live, () -> Theme.now().card());
        scroll.setColumnHeaderView(live.getTableHeader());
        JPanel top = Ui.clear(new BorderLayout(0, 14)), body = Ui.clear(new BorderLayout(0, 14));
        top.add(figures, BorderLayout.NORTH);
        top.add(bar, BorderLayout.CENTER);
        Ui.Column notes = new Ui.Column(6);
        Ui.Note gone = Ui.note("");
        gone.setVisible(false);
        notes.add(gone);
        notes.add(Ui.note("Statements that were already open may show up without their SQL or plan."));
        notes.add(problem());
        body.add(top, BorderLayout.NORTH);
        body.add(scroll, BorderLayout.CENTER);
        body.add(notes, BorderLayout.SOUTH);
        Ui.Button more = button("5 more minutes", Ui.Kind.TOOL, null);
        more.setVisible(ends > 0);
        stop = button("Stop and open", Ui.Kind.STOP, () -> finish(true));
        show(Step.RUN, "Tracing", target instanceof Target.Sessions ? "Now do whatever\u2019s slow, or leave it running" : "New sessions are picked up as they connect", body,
            footer(more, button("Stop and discard", Ui.Kind.TOOL, () -> finish(false)), stop), true, null);
        int[] ticks = {0};
        boolean[] asking = {false};
        Runnable tick = () -> {
            long now = running();
            going.show(clock(now), "", false);
            left.show(ends == 0 ? "When you say" : clock(Math.max(0, ends - now)), "", false);
            bar.setValue(ends == 0 ? 0 : (int) Math.min(1000, now * 1000 / ends));
            if (ends > 0 && now >= ends) {
                finish(true);
                return;
            }
            if (ticks[0]++ % LOOK != 0 || asking[0]) return;
            asking[0] = true;
            work(() -> collector.watch(), seen -> {
                asking[0] = false;
                live.show(seen.sessions());
                count.show(Units.count(seen.sessions().size()), "", false);
                gone.setText(seen.gone() == 1 ? "One session has disconnected. Its trace will still be fetched." : seen.gone() + " sessions have disconnected. Their traces will still be fetched.");
                gone.setVisible(seen.gone() > 0);
                say(null);
            }, e -> {
                asking[0] = false;
                say("Lost touch with the database, so this can\u2019t show what\u2019s happening. It\u2019ll connect again to stop the trace. " + describe(e));
            });
        };
        more.addActionListener(event -> { ends += 300; tick.run(); });
        timer = new javax.swing.Timer(1000, event -> tick.run());
        timer.start();
        tick.run();
    }
    static String clock(long seconds) {
        return seconds >= 3600 ? String.format("%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60) : String.format("%02d:%02d", seconds / 60, seconds % 60);
    }

    /** Switches tracing off, whatever happens next. */
    private void finish(boolean wanted) {
        if (timer != null) timer.stop();
        long length = running();
        Ui.Column body = new Ui.Column(12);
        Ui.Text doing = Ui.text("Switching tracing off\u2026", 0, Font.PLAIN);
        JProgressBar bar = new JProgressBar(0, 1000);
        bar.setPreferredSize(new Dimension(100, 6));
        bar.setIndeterminate(true);
        Path folder = folder();
        body.add(doing);
        body.add(bar);
        if (wanted) body.add(Ui.note("Saving to " + folder + (binds.isSelected() ? ". It has real bind values in it, so be careful who you send it to." : "")));
        body.add(problem());
        Ui.Button cancel = button("Cancel", Ui.Kind.TOOL, this::leave);
        cancel.setEnabled(false);
        show(Step.FETCH, wanted ? "Collecting the trace" : "Stopping", clock(length) + " traced", body, footer(null, cancel), false, null);
        cancelled = false;
        work(() -> { collector.stop(); return true; }, done -> {
            target = null;
            if (!wanted) {
                shut();
                return;
            }
            cancel.setEnabled(true);
            doing.setText("Tracing is off. Fetching the files\u2026");
            fetch(folder, bar);
        }, this::stuck);
    }
    private void fetch(Path folder, JProgressBar bar) {
        work(() -> collector.fetch(folder, share -> SwingUtilities.invokeLater(() -> {
            bar.setIndeterminate(false);
            bar.setValue((int) (share * 1000));
        }), () -> cancelled), files -> {
            if (files.isEmpty()) {
                ended("Nothing was recorded", "Tracing is off. Whatever you traced didn\u2019t run anything in that time, so there\u2019s nothing to open.", null);
                return;
            }
            shut();
            opened.accept(folder);
        }, e -> {
            if (e instanceof CancellationException) shut();
            else ended("The files couldn\u2019t be fetched", "Tracing is off, and they\u2019re still on the server. " + describe(e), button("Try again", Ui.Kind.PLAIN, () -> retry(folder)));
        });
    }
    private void retry(Path folder) {
        JProgressBar bar = new JProgressBar(0, 1000);
        bar.setPreferredSize(new Dimension(100, 6));
        bar.setIndeterminate(true);
        Ui.Column body = new Ui.Column(12);
        body.add(Ui.text("Fetching the files\u2026", 0, Font.PLAIN));
        body.add(bar);
        show(Step.FETCH, "Collecting the trace", "Tracing is off", body, footer(null, button("Cancel", Ui.Kind.TOOL, this::leave)), false, null);
        fetch(folder, bar);
    }
    private void ended(String title, String text, JComponent action) {
        Ui.Column body = new Ui.Column(12);
        body.add(Ui.note(text));
        go = button("Trace something else", Ui.Kind.PRIMARY, this::choose);
        show(Step.FETCH, title, database.name(), body, footer(action, button("Close", Ui.Kind.TOOL, this::leave), go), false, go);
    }
    /** It wouldn't stop, which is the one thing nobody should miss. */
    private void stuck(Exception e) {
        Ui.Column body = new Ui.Column(12);
        body.add(new Ui.Note("Tracing may still be on, and could carry on writing files. " + describe(e), () -> Theme.now().bad()));
        List<String> commands = target == null ? List.of() : target.off();
        body.add(Ui.text("Try again, or ask your DBA to run this", 0, Font.BOLD));
        body.add(code(commands));
        go = button("Try again", Ui.Kind.STOP, () -> finish(true));
        show(Step.STUCK, "Tracing couldn\u2019t be switched off", database.name(), body, footer(copy(commands), button("Close anyway", Ui.Kind.TOOL, this::shut), go), false, go);
    }

    /** Named after the database and the time, and never one that's there already. */
    private Path folder() {
        String base = (database.name().replaceAll("[^\\p{L}\\p{N} ._-]", "_").replaceFirst("^\\.+", "") + " " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm"))).strip();
        Path folder = traces.resolve(base);
        for (int i = 2; Files.exists(folder); i++) folder = traces.resolve(base + " (" + i + ")");
        return folder;
    }

    // -- Leaving ----------------------------------------------------------------

    /** Escape, Cancel or the window's own close button. */
    void leave() {
        switch (step) {
            case RUN -> {
                Ui.Column body = new Ui.Column(12);
                body.add(Ui.note("If this closed now, the trace would carry on without you and keep writing files on the server."));
                body.add(Ui.note(ends == 0 ? "It\u2019s still running while you decide." : "It\u2019s still running while you decide, and will stop by itself when its time is up."));
                go = button("Stop tracing and close", Ui.Kind.STOP, () -> finish(false));
                show(Step.LEAVE, "Tracing is still running", "What should happen to it?", body, footer(null, button("Keep tracing", Ui.Kind.TOOL, this::run), go), false, null);
                timer = new javax.swing.Timer(1000, event -> { if (ends > 0 && running() >= ends) finish(true); });
                timer.start();
            }
            case LEAVE -> run();
            case EDIT -> {
                if (databases.list().isEmpty()) shut();
                else connect();
            }
            case STUCK -> { }
            case FETCH -> {
                cancelled = true;
                if (target == null && !fetching()) shut();
            }
            default -> shut();
        }
    }
    /** Whether files are on their way, in which case cancelling them closes this. */
    private boolean fetching() {
        return getRootPane().getDefaultButton() == null;
    }
    private void shut() {
        if (closing) return;
        closing = true;
        if (timer != null) timer.stop();
        drop();
        worker.shutdown();
        password.setText("");
        dispose();
    }

    // -- For tests and pictures -------------------------------------------------

    Step step() { return step; }
    String problemText() { return problem != null && problem.isVisible() ? problem.getText() : null; }
    SessionTable sessions() { return sessions; }
    JCheckBox bindValues() { return binds; }
    Ui.Button main() { return step == Step.RUN ? stop : go; }
    String said() { return summary.getText(); }
    void stopAfter(long seconds) { ends = seconds; }
}
