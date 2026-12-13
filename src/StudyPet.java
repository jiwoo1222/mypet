import javax.swing.*;
import javax.swing.Timer;
import javax.swing.border.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.*;
import javax.sound.sampled.*;

/**
 * 공부메이트 데스크톱 펫 (v3)
 *
 * - 처음 켜면 이름을 물어보고, 그 뒤로는 기억해서 매번 "안녕하세요 OOO님!" 하고 불러줘요
 * - 학교(급식/시간표)는 아래 0번 상수에서, NEIS 인증키는 환경변수 STUDYPET_NEIS_KEY 로 설정해요
 * - 설정은 내 컴퓨터의 .studypet 폴더에 저장돼요 (다시 켜도 그대로!)
 * - 캐릭터는 내 '다운로드' 폴더의 gif/png가 메뉴에 자동으로 나와요
 * - 급식: 점심 -> (점심시간 후) 저녁 -> (저녁시간 후) 내일 아침 순서로 바뀌어요
 * - 뽀모도로가 바뀔 때 소리로 알려주고, 집중 기록(오늘/연속일)을 모아둬요
 * - 다음 교시를 쉬는 시간에 미리 알려줘요
 * - 할 일 목록, 디데이 여러 개, 학사일정, 트레이 아이콘, 윈도우 자동 실행
 */
public class StudyPet {

    // =====================================================
    //  0. 학교 / 인증키 설정  ★ 여기(코드)에서만 바꿔요 ★
    //     (메뉴에는 학교 설정 / 인증키 설정이 없어요. 이 아래 값만 고치면 돼요)
    // =====================================================
    /** NEIS 인증키 — 코드에 넣지 말고 환경변수 STUDYPET_NEIS_KEY 로 설정하세요 (없어도 실행은 됨) */
    static final String API_KEY = System.getenv("STUDYPET_NEIS_KEY") == null ? "" : System.getenv("STUDYPET_NEIS_KEY");
    static final String OFFICE_CODE = "F10";       // 시도교육청코드 (예: 서울 B10, 광주 F10)
    static final String SCHOOL_CODE = "7140392";   // 학교 코드 (NEIS 표준학교코드)
    static final String SCHOOL_TYPE = "his";       // 고등학교 his / 중학교 mis / 초등학교 els / 특수 sps
    static final String GRADE = "1";               // 학년
    static final String CLASS_NUM = "3";           // 반

    /** 이 시각이 지나면 급식이 "저녁"으로 바뀌어요 (점심시간 끝) */
    static final LocalTime LUNCH_END = LocalTime.of(13, 30);
    /** 이 시각이 지나면 급식이 "내일 아침"으로 바뀌어요 (저녁시간 끝) */
    static final LocalTime DINNER_END = LocalTime.of(19, 30);

    /** 교시 시작 시각 (1교시부터 순서대로). 우리 학교에 맞게 고치세요 */
    static final String[] PERIOD_START = {
            "08:40",   // 1교시
            "09:40",   // 2교시
            "10:40",   // 3교시
            "11:40",   // 4교시
            "13:30",   // 5교시
            "14:30",   // 6교시
            "15:30"    // 7교시
    };
    /** 다음 교시 시작 몇 분 전에 알려줄지 */
    static final int NEXT_CLASS_NOTICE_MIN = 5;

    // =====================================================
    //  1. 설정 저장소  (이름, 디데이, 학교 ... 전부 여기에 저장돼요)
    // =====================================================
    static final File SETTINGS_FILE =
            new File(System.getProperty("user.home"), ".studypet/settings.properties");
    static final Properties settings = new Properties();

    static void loadSettings() {
        if (!SETTINGS_FILE.exists()) return;
        try (Reader r = new InputStreamReader(new FileInputStream(SETTINGS_FILE), StandardCharsets.UTF_8)) {
            settings.load(r);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    static void saveSettings() {
        try {
            SETTINGS_FILE.getParentFile().mkdirs();
            try (Writer w = new OutputStreamWriter(new FileOutputStream(SETTINGS_FILE), StandardCharsets.UTF_8)) {
                settings.store(w, "StudyPet settings");
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /** 설정값 꺼내기 (없으면 빈 글자 "") */
    static String get(String key) {
        return settings.getProperty(key, "");
    }

    /** 설정값 저장하기 (바로 파일에도 저장돼요) */
    static void set(String key, String value) {
        settings.setProperty(key, value);
        saveSettings();
    }

    static int getInt(String key, int defaultValue) {
        try {
            return Integer.parseInt(get(key));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /** "on"/"off" 로 저장하는 설정 (기본은 켜짐) */
    static boolean isOn(String key) {
        return !get(key).equals("off");
    }

    static void setOn(String key, boolean on) {
        set(key, on ? "on" : "off");
    }

    static int focusMin() { return getInt("focusMin", 25); }
    static int breakMin() { return getInt("breakMin", 5); }

    // =====================================================
    //  2. 프로그램이 쓰는 변수들
    // =====================================================
    static JWindow petWindow;        // 펫이 떠 있는 창
    static JWindow bubbleWindow;     // 말풍선 창
    static BubblePanel bubblePanel;  // 말풍선 그림 + 글자
    static PetPanel petPanel;        // 펫 그림
    static JPopupMenu menu;          // 우클릭 메뉴
    static JMenu characterMenu;      // 캐릭터 고르는 메뉴
    static JMenu todoMenu;           // 할 일 메뉴
    static JMenu ddayMenu;           // 디데이 메뉴
    static TrayIcon trayIcon;        // 작업표시줄(트레이) 아이콘

    static Timer hideTimer;          // 말풍선 자동으로 숨기는 타이머
    static Timer pomoTimer;          // 뽀모도로 1초 타이머
    static Timer classTimer;         // 다음 교시 알림용 타이머 (30초마다)

    static TreeMap<Integer, String> todayPeriods;   // 오늘 시간표 (한 번만 받아와서 저장)
    static LocalDate periodsDate;                   // 그 시간표가 언제 것인지
    static int lastNoticedPeriod = -1;              // 같은 교시를 두 번 알리지 않게

    /** 뽀모도로 상태: 대기 / 집중 / 휴식 */
    enum Mode { IDLE, FOCUS, BREAK }

    static Mode mode = Mode.IDLE;
    static int secondsLeft = 0;      // 남은 시간(초)

    static Image characterImage;     // 지금 캐릭터 그림 (null이면 기본 동글이)
    static String currentCharacter = "builtin";
    static int drawW, drawH;         // 캐릭터를 화면에 그리는 크기

    static int pressX, pressY;       // 드래그할 때 마우스 잡은 위치
    static boolean dragged = false;

    // =====================================================
    //  3. 프로그램 시작
    // =====================================================
    public static void main(String[] args) {
        System.setProperty("awt.useSystemAAFontSettings", "on");   // 글자를 부드럽게
        System.setProperty("swing.aatext", "true");
        try {   // 윈도우/맥 기본 모양으로 (창이 더 예뻐요)
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception e) { }

        SwingUtilities.invokeLater(() -> {
            loadSettings();
            migrateOldDday();                     // 옛 디데이 1개 -> 새 목록으로 옮기기
            makePetWindow();
            makeBubbleWindow();
            makeMenu();
            makePomodoroTimer();
            makeClassTimer();                     // 다음 교시 알림
            setupTray();                          // 트레이 아이콘
            loadCharacter();
            positionPet();
            petWindow.setVisible(true);

            askNameIfFirstTime();                 // 처음이면 이름 물어보기
            showBubble(greetingText(), 6);        // 인사!
        });
    }

    // =====================================================
    //  4. 이름 / 인사
    // =====================================================
    static void askNameIfFirstTime() {
        if (!get("name").isEmpty()) return;       // 이미 알고 있으면 패스
        String name = ask("처음 만났네요! 이름을 알려주시겠어요?", "", null);
        if (name != null && !name.isEmpty()) set("name", name);
    }

    static String greetingText() {
        String name = get("name");
        String hello = name.isEmpty() ? "안녕하세요!" : "안녕하세요 " + name + "님!";
        String text = hello + "\n오늘도 같이 공부해요\n" + ddayText();
        int left = todoLeft();
        if (left > 0) text += "\n할 일이 " + left + "개 남았어요";
        return text;
    }

    /** 말 앞에 붙이는 호칭 (예: "민수님, ") */
    static String who() {
        return get("name").isEmpty() ? "" : get("name") + "님, ";
    }

    static void changeName() {
        String name = ask("새 이름을 알려주세요", get("name"), null);
        if (name == null || name.isEmpty()) return;
        set("name", name);
        showBubble("반가워요 " + name + "님!", 3);
    }

    // =====================================================
    //  5. 디데이 (여러 개 넣을 수 있어요)
    // =====================================================

    /** 목록 저장용 구분 기호 (설정 파일에 한 줄로 저장해요) */
    static final String SEP = "\u001F";

    static List<String> listOf(String key) {
        List<String> out = new ArrayList<>();
        for (String s : get(key).split(SEP)) if (!s.trim().isEmpty()) out.add(s);
        return out;
    }

    static void saveList(String key, List<String> items) {
        set(key, String.join(SEP, items));
    }

    /** 옛 버전(디데이 1개)에서 올라온 경우 새 목록으로 옮겨줘요 */
    static void migrateOldDday() {
        String date = get("ddayDate");
        if (date.isEmpty()) return;
        String name = get("ddayName").isEmpty() ? "디데이" : get("ddayName");
        List<String> items = listOf("ddays");
        items.add(name + "|" + date);
        settings.remove("ddayName");
        settings.remove("ddayDate");
        saveList("ddays", items);
    }

    /** 저장된 한 줄 "이름|날짜" -> {이름, 날짜}. 망가진 줄이면 null */
    static String[] parseDdayItem(String item) {
        int bar = item.lastIndexOf('|');
        if (bar < 0) return null;
        LocalDate date = parseDate(item.substring(bar + 1));
        if (date == null) return null;
        return new String[] { item.substring(0, bar), date.toString() };
    }

    /** 디데이 하나 = {이름, 날짜} */
    static List<String[]> ddays() {
        List<String[]> out = new ArrayList<>();
        for (String item : listOf("ddays")) {
            String[] dday = parseDdayItem(item);
            if (dday != null) out.add(dday);
        }
        // 가까운 날짜가 먼저 (지난 것은 뒤로)
        out.sort((a, b) -> {
            long da = ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(a[1]));
            long db = ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(b[1]));
            boolean pa = da < 0, pb = db < 0;
            if (pa != pb) return pa ? 1 : -1;
            return Long.compare(Math.abs(da), Math.abs(db));
        });
        return out;
    }

    static String ddayLabel(String[] dday) {
        long d = ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(dday[1]));
        String s;
        if (d > 0) s = "D-" + d;
        else if (d == 0) s = "D-Day!";
        else s = "D+" + (-d);
        return dday[0] + " " + s;
    }

    /** 가장 가까운 디데이 한 줄 (인사말에 써요) */
    static String ddayText() {
        List<String[]> list = ddays();
        if (list.isEmpty()) return "디데이: 아직 설정하지 않았어요!";
        return ddayLabel(list.get(0));
    }

    /** 디데이 전부 보여주기 (가까운 것부터 5개) */
    static String allDdayText() {
        List<String[]> list = ddays();
        if (list.isEmpty()) return "디데이가 없어요!\n우클릭 > 디데이 > 디데이 추가";
        StringBuilder sb = new StringBuilder("디데이");
        for (int i = 0; i < list.size() && i < 5; i++) sb.append("\n").append(ddayLabel(list.get(i)));
        return sb.toString();
    }

    static void addDday() {
        String title = ask("디데이 이름을 입력해 주세요\n(예: 기말고사, 수능)", "", null);
        if (title == null || title.isEmpty()) return;

        LocalDate date = null;
        while (date == null) {
            String s = ask("날짜를 입력해 주세요\n(예: 2026-12-18)", "", null);
            if (s == null) return;                       // 취소
            date = parseDate(s);
            if (date == null) info("날짜 형식이 맞지 않아요!\n예: 2026-12-18");
        }
        List<String> items = listOf("ddays");
        items.add(title.replace("|", " ") + "|" + date);
        saveList("ddays", items);
        showBubble(allDdayText(), 5);
    }

    static void removeDday() {
        List<String[]> list = ddays();
        if (list.isEmpty()) {
            info("지울 디데이가 없어요!");
            return;
        }
        String[] labels = new String[list.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = ddayLabel(list.get(i));
        String picked = ask("어떤 디데이를 지울까요?", labels[0], labels);
        if (picked == null) return;

        String[] gone = list.get(Arrays.asList(labels).indexOf(picked));
        List<String> items = listOf("ddays");
        items.removeIf(item -> Arrays.equals(parseDdayItem(item), gone));
        saveList("ddays", items);
        showBubble("'" + gone[0] + "' 디데이를 지웠어요", 3);
    }

    static void rebuildDdayMenu() {
        ddayMenu.removeAll();
        List<String[]> list = ddays();
        if (list.isEmpty()) addDisabled(ddayMenu, "(디데이가 없어요)");
        for (String[] d : list) addItem(ddayMenu, ddayLabel(d), () -> showBubble(ddayLabel(d), 4));
        ddayMenu.addSeparator();
        addItem(ddayMenu, "디데이 전부 보기", () -> showBubble(allDdayText(), 6));
        addItem(ddayMenu, "디데이 추가...", StudyPet::addDday);
        addItem(ddayMenu, "디데이 지우기...", StudyPet::removeDday);
    }

    /** "2026-12-18", "2026.12.18", "20261218" 모두 OK. 틀리면 null */
    static LocalDate parseDate(String s) {
        s = s.trim().replace(".", "-").replace("/", "-");
        if (s.matches("\\d{8}")) s = s.substring(0, 4) + "-" + s.substring(4, 6) + "-" + s.substring(6);
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    // =====================================================
    //  6. 입력창 도우미 (항상 맨 위에 떠요)
    // =====================================================

    static final String APP_TITLE = "공부메이트";

    /** 글자 입력받기. 취소하면 null. choices를 주면 목록에서 고르는 창이 돼요 */
    static String ask(String message, String initial, Object[] choices) {
        JOptionPane pane = new JOptionPane(message, JOptionPane.QUESTION_MESSAGE, JOptionPane.OK_CANCEL_OPTION);
        pane.setWantsInput(true);
        if (choices != null) pane.setSelectionValues(choices);
        pane.setInitialSelectionValue(initial);
        showOnTop(pane);

        Object clicked = pane.getValue();
        if (!(clicked instanceof Integer) || (Integer) clicked != JOptionPane.OK_OPTION) return null;
        Object input = pane.getInputValue();
        if (input == null || input == JOptionPane.UNINITIALIZED_VALUE) return null;
        return input.toString().trim();
    }

    /** 숫자만 입력받기. 취소하면 null */
    static String askNumber(String message, String initial) {
        while (true) {
            String s = ask(message, initial, null);
            if (s == null) return null;
            if (s.matches("\\d{1,3}")) return s;
            info("숫자만 입력해 주세요!");
        }
    }

    static void info(String message) {
        showOnTop(new JOptionPane(message, JOptionPane.INFORMATION_MESSAGE));
    }

    /** 대화창을 항상 맨 위에 띄우고, 닫힐 때까지 기다려요 */
    static void showOnTop(JOptionPane pane) {
        JDialog dialog = pane.createDialog(APP_TITLE);
        dialog.setAlwaysOnTop(true);
        dialog.setVisible(true);
        dialog.dispose();
    }

    // =====================================================
    //  7. 펫 창 만들기 (투명 + 항상 위 + 드래그)
    // =====================================================
    static void makePetWindow() {
        petWindow = new JWindow();
        petWindow.setAlwaysOnTop(true);
        petWindow.setFocusableWindowState(false);        // 공부하는 창의 포커스를 뺏지 않아요
        petWindow.setBackground(new Color(0, 0, 0, 0));  // 투명 배경

        petPanel = new PetPanel();
        petWindow.setContentPane(petPanel);

        MouseAdapter mouse = new MouseAdapter() {
            public void mousePressed(MouseEvent e) {
                pressX = e.getX();
                pressY = e.getY();
                dragged = false;
                if (e.isPopupTrigger()) showMenu(e);
            }
            public void mouseReleased(MouseEvent e) {
                if (e.isPopupTrigger()) showMenu(e);
                if (dragged) {                           // 옮겼으면 위치 기억하기
                    settings.setProperty("posX", String.valueOf(petWindow.getX()));
                    set("posY", String.valueOf(petWindow.getY()));
                }
            }
            public void mouseDragged(MouseEvent e) {     // 드래그하면 펫 이동
                dragged = true;
                petWindow.setLocation(e.getXOnScreen() - pressX, e.getYOnScreen() - pressY);
                if (bubbleWindow.isVisible()) placeBubble();   // 말풍선도 같이 따라가요
            }
        };
        petPanel.addMouseListener(mouse);
        petPanel.addMouseMotionListener(mouse);
    }

    /** 펫 시작 위치: 저번에 있던 곳, 없으면 화면 오른쪽 아래 */
    static void positionPet() {
        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        int x = screen.width - petWindow.getWidth() - 60;
        int y = screen.height - petWindow.getHeight() - 90;
        int savedX = getInt("posX", -1);
        int savedY = getInt("posY", -1);
        boolean onScreen = savedX >= 0 && savedY >= 0
                && savedX < screen.width - 40 && savedY < screen.height - 40;
        if (onScreen) {
            x = savedX;
            y = savedY;
        }
        petWindow.setLocation(x, y);
    }

    static void showMenu(MouseEvent e) {
        rebuildCharacterMenu();                          // 캐릭터 목록을 새로고침
        rebuildDdayMenu();
        rebuildTodoMenu();
        soundItem.setSelected(soundOn());
        classNoticeItem.setSelected(classNoticeOn());
        autoStartItem.setSelected(autoStartOn());
        menu.show(petPanel, e.getX(), e.getY());
    }

    // =====================================================
    //  8. 말풍선 창 만들기
    // =====================================================
    static void makeBubbleWindow() {
        bubbleWindow = new JWindow();
        bubbleWindow.setAlwaysOnTop(true);
        bubbleWindow.setFocusableWindowState(false);
        bubbleWindow.setBackground(new Color(0, 0, 0, 0));   // 투명 (말풍선 모양만 보이게)

        bubblePanel = new BubblePanel();
        bubbleWindow.setContentPane(bubblePanel);

        // 말풍선을 클릭하면 바로 닫기
        bubblePanel.addMouseListener(new MouseAdapter() {
            public void mouseClicked(MouseEvent e) {
                bubbleWindow.setVisible(false);
            }
        });

        // 몇 초 뒤에 자동으로 숨기는 타이머 (한 번만 실행)
        hideTimer = new Timer(5000, e -> bubbleWindow.setVisible(false));
        hideTimer.setRepeats(false);
    }

    /** 말풍선 보여주기: 글자, 몇 초 동안 보일지 */
    static void showBubble(String text, int seconds) {
        bubblePanel.setText(text);
        bubbleWindow.pack();
        placeBubble();
        bubbleWindow.setVisible(true);

        hideTimer.setInitialDelay(seconds * 1000);
        hideTimer.restart();
    }

    /** 말풍선을 펫 머리 위에 놓기 (펫이 움직이면 이 함수를 다시 불러서 따라가요) */
    static void placeBubble() {
        Dimension bs = bubbleWindow.getSize();
        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();

        int petCenterX = petWindow.getX() + petWindow.getWidth() / 2;
        // 시간표시(알약) 자리는 대기 중엔 비어 있으니 조금 더 가깝게 붙여요
        int anchorY = petWindow.getY() + (mode == Mode.IDLE ? 30 : 0);

        int x = petCenterX - bs.width / 2;
        x = Math.max(0, Math.min(x, screen.width - bs.width));   // 화면 밖으로 안 나가게
        int y = anchorY - bs.height;

        boolean below = false;
        if (y < 0) {                                  // 위쪽 공간이 없으면 펫 아래에
            below = true;
            y = petWindow.getY() + petWindow.getHeight();
        }
        bubblePanel.setTail(petCenterX - x, below);   // 꼬리가 펫을 가리키게
        bubbleWindow.setLocation(x, y);
    }

    // =====================================================
    //  9. 우클릭 메뉴
    // =====================================================
    static void makeMenu() {
        menu = new JPopupMenu();

        JMenuItem start = new JMenuItem("뽀모도로 시작");
        start.addActionListener(e -> {
            playSound(true);
            startMode(Mode.FOCUS, focusMin());
            bubbleWindow.setVisible(false);          // 타이머 중에는 말풍선 없이 조용히!
        });

        JMenuItem stop = new JMenuItem("뽀모도로 중지");
        stop.addActionListener(e -> {
            pomoTimer.stop();
            mode = Mode.IDLE;
            petPanel.repaint();
            showBubble("중지했어요. 수고했어요!", 3);
        });

        JMenuItem record = new JMenuItem("오늘 집중 기록");
        record.addActionListener(e -> showBubble(statText(), 6));

        JMenuItem meal = new JMenuItem("오늘 급식");
        meal.addActionListener(e -> showFromInternet(StudyPet::getMeal));

        JMenuItem table = new JMenuItem("오늘 시간표");
        table.addActionListener(e -> showFromInternet(StudyPet::getTimetable));

        JMenuItem schedule = new JMenuItem("학사일정");
        schedule.addActionListener(e -> showFromInternet(StudyPet::getSchedule));

        ddayMenu = new JMenu("디데이");
        todoMenu = new JMenu("할 일");

        // ---- 설정 메뉴 ----
        JMenu setting = new JMenu("설정");
        addItem(setting, "이름 바꾸기", StudyPet::changeName);
        addItem(setting, "뽀모도로 시간 설정", StudyPet::setupPomodoroTime);

        soundItem = new JCheckBoxMenuItem("알림 소리", soundOn());
        soundItem.addActionListener(e -> {
            setOn("sound", soundItem.isSelected());
            if (soundItem.isSelected()) playSound(true);
        });
        setting.add(soundItem);

        classNoticeItem = new JCheckBoxMenuItem("다음 교시 알림", classNoticeOn());
        classNoticeItem.addActionListener(e ->
                setOn("classNotice", classNoticeItem.isSelected()));
        setting.add(classNoticeItem);

        autoStartItem = new JCheckBoxMenuItem("윈도우 시작할 때 자동 실행", autoStartOn());
        autoStartItem.addActionListener(e -> setAutoStart(autoStartItem.isSelected()));
        setting.add(autoStartItem);

        characterMenu = new JMenu("캐릭터 바꾸기 (다운로드 폴더)");

        JMenuItem hide = new JMenuItem("숨기기 (트레이로)");
        hide.addActionListener(e -> hidePet());

        JMenuItem quit = new JMenuItem("종료");
        quit.addActionListener(e -> System.exit(0));

        menu.add(start);
        menu.add(stop);
        menu.add(record);
        menu.addSeparator();
        menu.add(meal);
        menu.add(table);
        menu.add(schedule);
        menu.addSeparator();
        menu.add(ddayMenu);
        menu.add(todoMenu);
        menu.addSeparator();
        menu.add(setting);
        menu.add(characterMenu);
        menu.addSeparator();
        if (SystemTray.isSupported()) menu.add(hide);
        menu.add(quit);
    }

    static JCheckBoxMenuItem soundItem, classNoticeItem, autoStartItem;

    static void addItem(JMenu parent, String label, Runnable action) {
        JMenuItem item = new JMenuItem(label);
        item.addActionListener(e -> action.run());
        parent.add(item);
    }

    /** 누를 수 없는 회색 안내 항목 (목록이 비었을 때) */
    static void addDisabled(JMenu parent, String label) {
        JMenuItem item = new JMenuItem(label);
        item.setEnabled(false);
        parent.add(item);
    }

    // =====================================================
    //  10. 캐릭터 고르기
    // =====================================================

    /** 지금 실행 중인 jar 파일 (또는 classes 폴더). 못 찾으면 null */
    static File codeLocation() {
        try {
            return new File(StudyPet.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (Exception e) {
            return null;
        }
    }

    /** 프로그램 파일이 있는 폴더 (fonts 폴더를 찾을 때 써요) */
    static File appFolder() {
        File here = codeLocation();
        if (here != null) {
            File folder = here.isDirectory() ? here : here.getParentFile();
            if (folder != null) return folder;
        }
        return new File(".");
    }

    /** 캐릭터는 무조건 내 '다운로드' 폴더에서 가져와요 */
    static File downloadsFolder() {
        File home = new File(System.getProperty("user.home"));
        File korean = new File(home, "다운로드");
        if (korean.isDirectory()) return korean;
        return new File(home, "Downloads");
    }

    /** 다운로드 폴더 안의 gif / png 파일 목록 */
    static File[] findCharacterFiles() {
        File[] files = downloadsFolder().listFiles((dir, name) -> {
            String n = name.toLowerCase();
            return n.endsWith(".gif") || n.endsWith(".png");
        });
        if (files == null) return new File[0];
        Arrays.sort(files);
        return files;
    }

    static String nameWithoutExt(File f) {
        String n = f.getName();
        return n.substring(0, n.lastIndexOf('.')).replace("_", " ");
    }

    static void rebuildCharacterMenu() {
        characterMenu.removeAll();

        JRadioButtonMenuItem basic = new JRadioButtonMenuItem("기본 동글이", currentCharacter.equals("builtin"));
        basic.addActionListener(e -> chooseCharacter("builtin"));
        characterMenu.add(basic);

        File[] files = findCharacterFiles();
        if (files.length == 0) addDisabled(characterMenu, "(다운로드 폴더에 GIF/PNG가 없어요)");
        for (File f : files) {
            String path = f.getAbsolutePath();
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(nameWithoutExt(f), currentCharacter.equals(path));
            item.addActionListener(e -> chooseCharacter(path));
            characterMenu.add(item);
        }

        characterMenu.addSeparator();
        addItem(characterMenu, "다운로드 폴더에서 직접 고르기...", StudyPet::pickCharacterFile);
    }

    static void chooseCharacter(String path) {
        set("character", path);
        loadCharacter();
        showBubble("짜잔! 저예요 :)", 2);
    }

    static void pickCharacterFile() {
        JFileChooser chooser = new JFileChooser() {
            protected JDialog createDialog(Component parent) throws HeadlessException {
                JDialog d = super.createDialog(parent);
                d.setAlwaysOnTop(true);
                return d;
            }
        };
        chooser.setDialogTitle("캐릭터로 쓸 GIF/PNG 고르기 (다운로드 폴더)");
        chooser.setCurrentDirectory(downloadsFolder());          // 항상 다운로드 폴더에서 시작
        chooser.setFileFilter(new FileNameExtensionFilter("GIF / PNG 그림", "gif", "png"));
        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            chooseCharacter(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    /** 저장된 캐릭터를 불러와서 펫에 적용 */
    static void loadCharacter() {
        String saved = get("character");
        if (saved.isEmpty()) saved = "builtin";           // 처음 실행: 기본 동글이

        // 파일을 옮겨서 저장된 경로가 없어졌다면, 다운로드 폴더에서 같은 이름을 찾아봐요
        if (!saved.equals("builtin") && !new File(saved).exists()) {
            File moved = new File(downloadsFolder(), new File(saved).getName());
            if (moved.exists()) saved = moved.getAbsolutePath();
        }

        characterImage = null;
        currentCharacter = "builtin";

        if (!saved.equals("builtin") && new File(saved).exists()) {
            ImageIcon icon = new ImageIcon(saved);
            int w = icon.getIconWidth();
            int h = icon.getIconHeight();
            if (w > 0 && h > 0) {
                double scale = Math.min(1.0, Math.min((double) CHAR_MAX_W / w, (double) CHAR_MAX_H / h));   // 너무 크면 줄이기
                drawW = (int) Math.round(w * scale);
                drawH = (int) Math.round(h * scale);
                characterImage = icon.getImage();
                currentCharacter = saved;
            }
        }
        applyPetSize();
        petPanel.repaint();
    }

    /** 캐릭터 크기에 맞게 펫 창 크기 조절 (발 위치는 그대로) */
    static void applyPetSize() {
        int w = characterImage == null ? BLOB_W : Math.max(drawW, 100);
        int h = characterImage == null ? BLOB_H : drawH + 38;
        int bottom = petWindow.getY() + petWindow.getHeight();
        petPanel.setPreferredSize(new Dimension(w, h));
        petWindow.pack();
        petWindow.setLocation(petWindow.getX(), bottom - petWindow.getHeight());
    }

    // =====================================================
    //  11. 뽀모도로
    // =====================================================
    static void makePomodoroTimer() {
        // 1초마다 실행돼요
        pomoTimer = new Timer(1000, e -> {
            secondsLeft--;

            if (secondsLeft <= 0) {
                // 말풍선은 띄우지 않아요. 대신 소리로 알려주고 시간표시 색이 바뀌어요
                if (mode == Mode.FOCUS) {            // 집중 끝 -> 휴식
                    addFocusRecord(focusMin());        // 집중 한 번 완료! 기록에 남겨요
                    playSound(false);                  // 내려가는 소리 = 쉬는 시간
                    startMode(Mode.BREAK, breakMin());
                } else {                               // 휴식 끝 -> 다시 집중
                    playSound(true);                   // 올라가는 소리 = 집중 시작
                    startMode(Mode.FOCUS, focusMin());
                }
            }
            petPanel.repaint();
        });
    }

    static void startMode(Mode newMode, int minutes) {
        mode = newMode;
        secondsLeft = minutes * 60;
        pomoTimer.restart();
        petPanel.repaint();
    }

    static void setupPomodoroTime() {
        String f = askNumber("집중 시간(분)을 입력해 주세요", String.valueOf(focusMin()));
        if (f == null) return;
        String b = askNumber("쉬는 시간(분)을 입력해 주세요", String.valueOf(breakMin()));
        if (b == null) return;
        if (Integer.parseInt(f) < 1 || Integer.parseInt(b) < 1) {
            info("1분 이상으로 입력해 주세요!");
            return;
        }
        settings.setProperty("focusMin", f);
        set("breakMin", b);
        showBubble("집중 " + f + "분 / 휴식 " + b + "분으로 바꿨어요", 4);
    }

    // =====================================================
    //  11-A. 알림 소리 (삐- 소리를 직접 만들어서 내요)
    // =====================================================
    static boolean soundOn() { return isOn("sound"); }

    /** 올라가는 소리(집중 시작) / 내려가는 소리(쉬는 시간) */
    static void playSound(boolean up) {
        if (!soundOn()) return;
        new Thread(() -> {
            try {
                if (up) { tone(784, 110); tone(1047, 170); }
                else    { tone(1047, 110); tone(659, 200); }
            } catch (Exception e) { }
        }).start();
    }

    /** 삐 소리 한 번 (freq = 음 높이, ms = 길이) */
    static void tone(int freq, int ms) throws Exception {
        float rate = 44100f;
        int count = (int) (rate * ms / 1000);
        byte[] data = new byte[count];
        for (int i = 0; i < count; i++) {
            double fade = Math.min(1.0, Math.min(i, count - i) / (rate * 0.02));   // 끝에서 부드럽게
            data[i] = (byte) (Math.sin(2 * Math.PI * freq * i / rate) * 70 * fade);
        }
        AudioFormat format = new AudioFormat(rate, 8, 1, true, false);
        try (SourceDataLine line = AudioSystem.getSourceDataLine(format)) {
            line.open(format);
            line.start();
            line.write(data, 0, data.length);
            line.drain();
        }
    }

    // =====================================================
    //  11-B. 집중 기록 (오늘 몇 번 / 몇 분, 연속 며칠)
    // =====================================================

    static String statKey(LocalDate date) {
        return "stat." + date;
    }

    /** 그 날 기록 {횟수, 분} (기록이 없거나 망가졌으면 {0, 0}) */
    static int[] readStat(LocalDate date) {
        String[] v = get(statKey(date)).split(",");
        if (v.length != 2) return new int[] { 0, 0 };
        try {
            return new int[] { Integer.parseInt(v[0]), Integer.parseInt(v[1]) };
        } catch (NumberFormatException e) {
            return new int[] { 0, 0 };
        }
    }

    /** 집중 한 번 끝났을 때 기록에 더하기 */
    static void addFocusRecord(int minutes) {
        LocalDate today = LocalDate.now();
        int[] old = readStat(today);
        set(statKey(today), (old[0] + 1) + "," + (old[1] + minutes));
    }

    /** 그 날 집중 횟수 (기록이 없으면 0) */
    static int focusCountOf(LocalDate date) {
        return readStat(date)[0];
    }

    static int focusMinutesOf(LocalDate date) {
        return readStat(date)[1];
    }

    static String statText() {
        int count = focusCountOf(LocalDate.now());
        int minutes = focusMinutesOf(LocalDate.now());

        // 연속 며칠 했는지 (오늘 아직 안 했으면 어제부터 세요)
        LocalDate day = count > 0 ? LocalDate.now() : LocalDate.now().minusDays(1);
        int streak = 0;
        while (focusCountOf(day) > 0) {
            streak++;
            day = day.minusDays(1);
        }

        if (count == 0 && streak == 0) return "오늘은 아직 집중 기록이 없어요\n뽀모도로 시작해 볼까요?";
        String text = "오늘 집중 " + count + "번 / " + minutes + "분";
        if (streak > 1) text += "\n연속 " + streak + "일 째예요! 대단해요";
        else if (streak == 1 && count > 0) text += "\n오늘도 시작했어요!";
        return text;
    }

    // =====================================================
    //  11-C. 할 일 목록
    // =====================================================

    /** 저장 형태: "0:할 일 내용" (0 = 아직, 1 = 완료) */
    static int todoLeft() {
        int left = 0;
        for (String t : listOf("todos")) if (t.startsWith("0:")) left++;
        return left;
    }

    static void addTodo() {
        String text = ask("할 일을 적어주세요\n(예: 수학 문제집 10쪽)", "", null);
        if (text == null || text.isEmpty()) return;
        List<String> items = listOf("todos");
        items.add("0:" + text.replace(SEP, " "));
        saveList("todos", items);
        showBubble("할 일을 추가했어요\n(" + todoLeft() + "개 남음)", 3);
        petPanel.repaint();
    }

    static void toggleTodo(int index) {
        List<String> items = listOf("todos");
        if (index < 0 || index >= items.size()) return;
        String item = items.get(index);
        boolean done = item.startsWith("1:");
        items.set(index, (done ? "0:" : "1:") + item.substring(2));
        saveList("todos", items);
        if (!done) {
            int left = todoLeft();
            showBubble(left == 0 ? "할 일 끝! 정말 멋져요" : "하나 끝냈어요!\n(" + left + "개 남음)", 3);
        }
        petPanel.repaint();
    }

    static void clearDoneTodos() {
        List<String> items = listOf("todos");
        items.removeIf(t -> t.startsWith("1:"));
        saveList("todos", items);
        showBubble("완료한 할 일을 지웠어요", 3);
        petPanel.repaint();
    }

    static void clearAllTodos() {
        set("todos", "");
        showBubble("할 일을 전부 지웠어요", 3);
        petPanel.repaint();
    }

    static void rebuildTodoMenu() {
        todoMenu.removeAll();
        int left = todoLeft();
        todoMenu.setText(left > 0 ? "할 일 (" + left + ")" : "할 일");

        List<String> items = listOf("todos");
        if (items.isEmpty()) addDisabled(todoMenu, "(할 일이 없어요)");
        for (int i = 0; i < items.size(); i++) {
            String item = items.get(i);
            final int index = i;
            JCheckBoxMenuItem check = new JCheckBoxMenuItem(item.substring(2), item.startsWith("1:"));
            check.addActionListener(e -> toggleTodo(index));
            todoMenu.add(check);
        }
        todoMenu.addSeparator();
        addItem(todoMenu, "할 일 추가...", StudyPet::addTodo);
        addItem(todoMenu, "완료한 할 일 지우기", StudyPet::clearDoneTodos);
        addItem(todoMenu, "전부 지우기", StudyPet::clearAllTodos);
    }

    // =====================================================
    //  11-D. 다음 교시 알림 (쉬는 시간에 미리 알려줘요)
    // =====================================================
    static boolean classNoticeOn() { return isOn("classNotice"); }

    static void makeClassTimer() {
        classTimer = new Timer(30 * 1000, e -> checkNextClass());   // 30초마다 확인
        classTimer.setInitialDelay(5000);
        classTimer.start();
    }

    static void checkNextClass() {
        if (!classNoticeOn() || !schoolReady()) return;

        java.time.DayOfWeek day = LocalDate.now().getDayOfWeek();
        if (day == java.time.DayOfWeek.SATURDAY || day == java.time.DayOfWeek.SUNDAY) return;

        LocalTime now = LocalTime.now();
        for (int i = 0; i < PERIOD_START.length; i++) {
            LocalTime start;
            try {
                start = LocalTime.parse(PERIOD_START[i]);
            } catch (Exception e) {
                continue;
            }
            LocalTime noticeAt = start.minusMinutes(NEXT_CLASS_NOTICE_MIN);
            int period = i + 1;
            // 알림 시각부터 교시 시작 전까지 사이에 있으면 (한 교시당 한 번만)
            if (!now.isBefore(noticeAt) && now.isBefore(start) && lastNoticedPeriod != period) {
                lastNoticedPeriod = period;
                noticeNextClass(period);
                return;
            }
        }
    }

    static void noticeNextClass(int period) {
        runInBackground(() -> {
            TreeMap<Integer, String> periods = todayPeriodsCached();
            if (periods == null) return null;
            String subject = periods.get(period);
            return subject == null || subject.isEmpty() ? null : subject;
        }, subject -> showBubble("다음은 " + subject + "이에요\n(" + period + "교시, " + NEXT_CLASS_NOTICE_MIN + "분 뒤)", 6));
    }

    /** 오늘 시간표를 한 번만 받아와서 저장해 두고 씁니다 */
    static TreeMap<Integer, String> todayPeriodsCached() {
        if (todayPeriods != null && LocalDate.now().equals(periodsDate)) return todayPeriods;
        TreeMap<Integer, String> fetched = fetchPeriods(today());
        if (fetched == null) return null;
        todayPeriods = fetched;
        periodsDate = LocalDate.now();
        return todayPeriods;
    }

    // =====================================================
    //  11-E. 트레이 아이콘 / 숨기기
    // =====================================================
    static void setupTray() {
        if (!SystemTray.isSupported()) return;
        try {
            Image icon = makeTrayImage();
            PopupMenu trayMenu = new PopupMenu();

            MenuItem show = new MenuItem("펫 보이기");
            show.addActionListener(e -> SwingUtilities.invokeLater(StudyPet::showPet));
            MenuItem hide = new MenuItem("펫 숨기기");
            hide.addActionListener(e -> SwingUtilities.invokeLater(StudyPet::hidePet));
            MenuItem quit = new MenuItem("종료");
            quit.addActionListener(e -> System.exit(0));

            trayMenu.add(show);
            trayMenu.add(hide);
            trayMenu.addSeparator();
            trayMenu.add(quit);

            trayIcon = new TrayIcon(icon, "공부메이트 펫", trayMenu);
            trayIcon.setImageAutoSize(true);
            trayIcon.addActionListener(e -> SwingUtilities.invokeLater(StudyPet::showPet));   // 더블클릭
            SystemTray.getSystemTray().add(trayIcon);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /** 트레이에 쓸 작은 아이콘을 직접 그려요 */
    static Image makeTrayImage() {
        int s = 16;
        java.awt.image.BufferedImage img =
                new java.awt.image.BufferedImage(s, s, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(255, 230, 150));
        g.fillOval(1, 1, s - 2, s - 2);
        g.setColor(Color.DARK_GRAY);
        g.drawOval(1, 1, s - 2, s - 2);
        g.fillOval(5, 6, 2, 3);
        g.fillOval(10, 6, 2, 3);
        g.dispose();
        return img;
    }

    static void hidePet() {
        bubbleWindow.setVisible(false);
        petWindow.setVisible(false);
        if (trayIcon != null) trayIcon.displayMessage("공부메이트 펫",
                "트레이에 숨었어요. 아이콘을 더블클릭하면 다시 나와요!", TrayIcon.MessageType.NONE);
    }

    static void showPet() {
        petWindow.setVisible(true);
        showBubble("다시 왔어요!", 3);
    }

    // =====================================================
    //  11-F. 윈도우 시작할 때 자동 실행
    // =====================================================

    /** 시작프로그램 폴더에 넣을 실행 파일 */
    static File startupFile() {
        String appData = System.getenv("APPDATA");
        if (appData == null) return null;
        return new File(appData + "\\Microsoft\\Windows\\Start Menu\\Programs\\Startup\\StudyPet.bat");
    }

    static boolean autoStartOn() {
        File f = startupFile();
        return f != null && f.exists();
    }

    /** jar로 실행 중일 때만 자동 실행을 등록할 수 있어요 */
    static File runningJar() {
        File f = codeLocation();
        if (f != null && f.isFile() && f.getName().toLowerCase().endsWith(".jar")) return f;
        return null;
    }

    static void setAutoStart(boolean on) {
        File target = startupFile();
        if (target == null) {
            info("이 컴퓨터에서는 자동 실행을 등록할 수 없어요.\n(윈도우에서만 돼요)");
            autoStartItem.setSelected(false);
            return;
        }
        try {
            if (!on) {
                target.delete();
                showBubble("자동 실행을 껐어요", 3);
                return;
            }
            File jar = runningJar();
            if (jar == null) {
                info("자동 실행은 StudyPet.jar 로 실행했을 때만 등록돼요.\n(StudyPet_run.bat 으로 켜보세요)");
                autoStartItem.setSelected(false);
                return;
            }
            String bat = "@echo off\r\n"
                    + "cd /d \"" + jar.getParentFile().getAbsolutePath() + "\"\r\n"
                    + "start \"\" javaw -jar \"" + jar.getAbsolutePath() + "\"\r\n";
            target.getParentFile().mkdirs();
            try (Writer w = new OutputStreamWriter(new FileOutputStream(target), StandardCharsets.UTF_8)) {
                w.write(bat);
            }
            showBubble("이제 컴퓨터를 켜면\n저도 같이 나올게요!", 4);
        } catch (Exception e) {
            info("자동 실행 설정에 실패했어요.\n" + e.getMessage());
            autoStartItem.setSelected(autoStartOn());
        }
    }

    // =====================================================
    //  12. 학교 정보 (맨 위 상수에서 읽어와요 - 코드에서만 바꿔요)
    // =====================================================
    static boolean schoolReady() {
        return !OFFICE_CODE.isEmpty() && !SCHOOL_CODE.isEmpty();
    }

    /** 값이 비어 있으면 기본값을 써요 */
    static String orDefault(String value, String fallback) {
        return value.isEmpty() ? fallback : value;
    }

    static String grade()      { return orDefault(GRADE, "1"); }
    static String classNum()   { return orDefault(CLASS_NUM, "1"); }
    static String schoolType() { return orDefault(SCHOOL_TYPE, "his"); }

    // =====================================================
    //  13. NEIS에서 급식 / 시간표 받아오기
    // =====================================================

    /** 인터넷 작업은 오래 걸릴 수 있어서 따로 스레드에서 실행해요 (펫이 안 멈춰요) */
    static void showFromInternet(Supplier<String> job) {
        if (!schoolReady()) {
            showBubble("학교 정보가 비어 있어요!\nStudyPet.java 맨 위의\nOFFICE_CODE / SCHOOL_CODE를 채워주세요", 6);
            return;
        }
        showBubble("불러오는 중...", 2);
        runInBackground(job, result -> showBubble(result, 8));
    }

    /**
     * 오래 걸리는 일(job)은 따로 스레드에서 하고, 결과는 화면 스레드에서 onDone 으로 받아요.
     * job 이 null 을 돌려주면 onDone 은 부르지 않아요
     */
    static <T> void runInBackground(Supplier<T> job, Consumer<T> onDone) {
        new Thread(() -> {
            T result = job.get();
            if (result != null) SwingUtilities.invokeLater(() -> onDone.accept(result));
        }).start();
    }

    /** 주소로 접속해서 결과 글자를 통째로 받아와요 */
    static String fetch(String url) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    static String today() {
        return LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);  // 예: 20261103
    }

    static String keyPart() {
        return API_KEY.isEmpty() ? "" : "&KEY=" + API_KEY;
    }

    /** NEIS 주소 앞부분 (서비스 이름 + 인증키 + 교육청/학교 코드). 뒤에 조건만 붙이면 돼요 */
    static String neisUrl(String service, String options) {
        return "https://open.neis.go.kr/hub/" + service + "?Type=json" + options + keyPart()
                + "&ATPT_OFCDC_SC_CODE=" + OFFICE_CODE
                + "&SD_SCHUL_CODE=" + SCHOOL_CODE;
    }

    /** 결과 글자를 "한 줄(row) 단위"로 쪼개기 */
    static String[] splitRows(String body) {
        return body.split("(?=\\{\"ATPT_OFCDC_SC_CODE\")");
    }

    /** "NAME":"값" 에서 값 꺼내기 (없으면 "") */
    static String field(String text, String name) {
        Matcher m = Pattern.compile("\"" + name + "\":\"(.*?)\"").matcher(text);
        return m.find() ? m.group(1) : "";
    }

    static String ymd(LocalDate date) {
        return date.format(DateTimeFormatter.BASIC_ISO_DATE);
    }

    /**
     * 급식 보여주기 (시간에 따라 자동으로 바뀌어요)
     *  - 점심시간 전       -> 오늘 점심
     *  - 점심시간 ~ 저녁   -> 오늘 저녁
     *  - 저녁시간 후       -> 내일 아침
     */
    static String getMeal() {
        LocalTime now = LocalTime.now();
        LocalDate today = LocalDate.now();

        if (now.isAfter(DINNER_END)) {                           // 저녁까지 다 먹었으면 내일 아침!
            LocalDate tomorrow = today.plusDays(1);
            String breakfast = mealOf(tomorrow, "1");
            if (breakfast == null) return mealError();
            if (!breakfast.isEmpty()) return "내일 아침\n" + breakfast;
            String lunch = mealOf(tomorrow, "2");                // 아침 급식이 없는 학교면 내일 점심
            if (lunch != null && !lunch.isEmpty()) return "내일 점심\n" + lunch;
            return "내일 급식 정보가 아직 없어요";
        }

        boolean afterLunch = now.isAfter(LUNCH_END);
        String meal = mealOf(today, afterLunch ? "3" : "2");
        if (meal == null) return mealError();
        if (!meal.isEmpty()) return (afterLunch ? "오늘 저녁\n" : "오늘 점심\n") + meal;

        if (afterLunch) {                                        // 저녁 급식이 없는 학교면 점심이라도
            String lunch = mealOf(today, "2");
            if (lunch != null && !lunch.isEmpty()) return "오늘 점심\n" + lunch;
        }
        return "오늘은 급식 정보가 없어요";
    }

    static String mealError() {
        return "급식을 불러오지 못했어요\n(인터넷 / 설정을 확인해 주세요)";
    }

    /** 급식 한 끼 가져오기 (1=아침, 2=점심, 3=저녁). 정보가 없으면 "", 실패하면 null */
    static String mealOf(LocalDate date, String mealCode) {
        try {
            String url = neisUrl("mealServiceDietInfo", "")
                    + "&MLSV_YMD=" + ymd(date)
                    + "&MMEAL_SC_CODE=" + mealCode;

            String raw = field(fetch(url), "DDISH_NM");
            if (raw.isEmpty()) return "";

            return raw.replace("<br/>", "\n")                    // 줄바꿈으로 바꾸기
                      .replaceAll("\\([0-9.]+\\)", "");          // 알레르기 번호 (1.2.5) 지우기

        } catch (Exception e) {
            return null;
        }
    }

    /** 그 날 시간표를 교시별로 받아오기. 실패하면 null */
    static TreeMap<Integer, String> fetchPeriods(String ymdText) {
        try {
            String url = neisUrl(schoolType() + "Timetable", "&pSize=20")
                    + "&ALL_TI_YMD=" + ymdText
                    + "&GRADE=" + grade()
                    + "&CLASS_NM=" + classNum();

            // 교시 순서대로 정렬해서 모으기 (TreeMap = 자동 정렬)
            TreeMap<Integer, String> periods = new TreeMap<>();
            for (String row : splitRows(fetch(url))) {
                String perio = field(row, "PERIO");
                String subject = field(row, "ITRT_CNTNT");
                if (perio.matches("\\d+") && !subject.isEmpty()) {
                    periods.merge(Integer.parseInt(perio), subject, (a, b) -> a.equals(b) ? a : a + " / " + b);
                }
            }
            return periods;
        } catch (Exception e) {
            return null;
        }
    }

    /** 오늘 시간표 */
    static String getTimetable() {
        TreeMap<Integer, String> periods = todayPeriodsCached();
        if (periods == null) return "시간표를 불러오지 못했어요\n(인터넷 / 설정을 확인해 주세요)";
        if (periods.isEmpty()) return "오늘은 시간표 정보가 없어요";

        StringBuilder sb = new StringBuilder("오늘 시간표 (" + grade() + "-" + classNum() + ")\n");
        for (var entry : periods.entrySet()) {
            sb.append(entry.getKey()).append("교시  ").append(entry.getValue()).append("\n");
        }
        return sb.toString();
    }

    /** 다가오는 학사일정 (오늘부터 60일, 최대 6개) */
    static String getSchedule() {
        try {
            LocalDate from = LocalDate.now();
            LocalDate to = from.plusDays(60);
            String url = neisUrl("SchoolSchedule", "&pSize=100")
                    + "&AA_FROM_YMD=" + ymd(from)
                    + "&AA_TO_YMD=" + ymd(to);

            TreeMap<String, String> events = new TreeMap<>();     // 날짜 순 정렬
            for (String row : splitRows(fetch(url))) {
                String date = field(row, "AA_YMD");
                String name = field(row, "EVENT_NM").trim();
                if (!date.matches("\\d{8}") || name.isEmpty() || name.equals("-")) continue;
                events.merge(date + "|" + name, name, (a, b) -> a);
            }
            if (events.isEmpty()) return "다가오는 학사일정이 없어요";

            StringBuilder sb = new StringBuilder("다가오는 학사일정\n");
            int shown = 0;
            for (String key : events.keySet()) {
                String date = key.substring(0, 8);
                String name = key.substring(9);
                LocalDate d = LocalDate.parse(date, DateTimeFormatter.BASIC_ISO_DATE);
                long days = ChronoUnit.DAYS.between(LocalDate.now(), d);
                String when = days == 0 ? "오늘" : "D-" + days;
                sb.append(d.getMonthValue()).append("/").append(d.getDayOfMonth())
                  .append(" ").append(name).append(" (").append(when).append(")\n");
                if (++shown >= 6) break;
            }
            return sb.toString();

        } catch (Exception e) {
            return "학사일정을 불러오지 못했어요\n(인터넷 / 설정을 확인해 주세요)";
        }
    }

    // =====================================================
    //  14. 펫 그림 그리기
    // =====================================================

    /** 기본 동글이일 때 펫 창 크기 */
    static final int BLOB_W = 120, BLOB_H = 148;
    /** 캐릭터 그림 최대 크기 (이보다 크면 줄여요) */
    static final int CHAR_MAX_W = 220, CHAR_MAX_H = 170;

    /** 이전 그림 지우기 (투명 창에서 잔상이 남지 않게) */
    static void clearTransparent(Graphics2D g2, JComponent c) {
        g2.setComposite(AlphaComposite.Clear);
        g2.fillRect(0, 0, c.getWidth(), c.getHeight());
        g2.setComposite(AlphaComposite.SrcOver);
    }
    static class PetPanel extends JPanel {
        PetPanel() {
            setOpaque(false);                              // 배경 투명
            setPreferredSize(new Dimension(BLOB_W, BLOB_H));
        }

        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            clearTransparent(g2, this);

            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);

            if (characterImage != null) {
                // GIF/PNG 캐릭터: 아래쪽 가운데에 그리기 (GIF는 알아서 움직여요)
                int x = (getWidth() - drawW) / 2;
                int y = getHeight() - drawH;
                g2.drawImage(characterImage, x, y, drawW, drawH, this);
            } else {
                drawBlob(g2);
            }
            drawTimer(g2);
            drawTodoBadge(g2);
            g2.dispose();
        }

        /** 남은 할 일 개수를 펫 옆에 작게 표시 */
        void drawTodoBadge(Graphics2D g0) {
            int left = todoLeft();
            if (left <= 0) return;
            Graphics2D g2 = (Graphics2D) g0.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            String text = left > 9 ? "9+" : String.valueOf(left);
            int size = 20;
            int x = getWidth() - size - 2;
            int y = getHeight() - size - 2;

            g2.setColor(new Color(90, 70, 50));
            g2.fillOval(x - 1, y - 1, size + 2, size + 2);
            g2.setColor(new Color(255, 205, 100));
            g2.fillOval(x, y, size, size);

            g2.setColor(new Color(70, 55, 40));
            g2.setFont(new Font("맑은 고딕", Font.BOLD, 12));
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(text, x + (size - fm.stringWidth(text)) / 2, y + (size + fm.getAscent()) / 2 - 2);
            g2.dispose();
        }

        /** 기본 동글이 */
        void drawBlob(Graphics2D g0) {
            Graphics2D g2 = (Graphics2D) g0.create();
            g2.translate(0, 8);
            // 몸 색: 대기=노랑, 집중=분홍, 휴식=하늘색
            Color body;
            if (mode == Mode.FOCUS) body = new Color(255, 190, 190);
            else if (mode == Mode.BREAK) body = new Color(190, 230, 255);
            else body = new Color(255, 230, 150);

            g2.setColor(body);
            g2.fillOval(15, 35, 90, 90);
            g2.setColor(Color.DARK_GRAY);
            g2.setStroke(new BasicStroke(2));
            g2.drawOval(15, 35, 90, 90);

            // 눈: 집중할 땐 진지한 선, 아닐 땐 동그란 눈
            if (mode == Mode.FOCUS) {
                g2.drawLine(38, 78, 52, 78);
                g2.drawLine(68, 78, 82, 78);
            } else {
                g2.fillOval(40, 70, 10, 14);
                g2.fillOval(70, 70, 10, 14);
            }
            g2.drawArc(50, 86, 20, 14, 180, 180);          // 웃는 입
            g2.dispose();
        }

        // 5x7 도트 숫자 ('1' 인 칸을 네모로 칠해요)
        static final String[][] DIGITS = {
            {"01110","10001","10011","10101","11001","10001","01110"},   // 0
            {"00100","01100","00100","00100","00100","00100","01110"},   // 1
            {"01110","10001","00001","00010","00100","01000","11111"},   // 2
            {"11110","00001","00001","01110","00001","00001","11110"},   // 3
            {"00010","00110","01010","10010","11111","00010","00010"},   // 4
            {"11111","10000","11110","00001","00001","10001","01110"},   // 5
            {"00110","01000","10000","11110","10001","10001","01110"},   // 6
            {"11111","00001","00010","00100","01000","01000","01000"},   // 7
            {"01110","10001","10001","01110","10001","10001","01110"},   // 8
            {"01110","10001","10001","01111","00001","00010","01100"}    // 9
        };

        /** 남은 시간 표시: 도트(픽셀) 숫자 (집중/휴식 중일 때만) */
        void drawTimer(Graphics2D g0) {
            if (mode == Mode.IDLE) return;
            Graphics2D g2 = (Graphics2D) g0.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);  // 도트는 또렷하게

            String t = String.format("%02d:%02d", secondsLeft / 60, secondsLeft % 60);
            int cell = 3;                                  // 도트 한 칸 크기(픽셀)

            // 글자 전체 폭 계산 (숫자 5칸, 콜론 1칸, 사이 간격 1칸)
            int cells = -1;
            for (char c : t.toCharArray()) cells += (c == ':' ? 1 : 5) + 1;
            int boxW = cells * cell + 14;
            int boxH = 7 * cell + 14;
            int x0 = (getWidth() - boxW) / 2;
            int y0 = 3;

            // 집중=빨강, 휴식=파랑
            boolean focus = mode == Mode.FOCUS;
            Color border = focus ? new Color(110, 25, 40) : new Color(25, 55, 120);
            Color back = focus ? new Color(215, 70, 85) : new Color(70, 140, 225);
            Color light = focus ? new Color(255, 150, 160) : new Color(160, 205, 255);

            // 테두리 (모서리를 계단 모양으로 깎아서 도트 느낌)
            g2.setColor(border);
            g2.fillRect(x0 + 3, y0, boxW - 6, boxH);
            g2.fillRect(x0, y0 + 3, boxW, boxH - 6);
            // 안쪽 배경
            g2.setColor(back);
            g2.fillRect(x0 + 6, y0 + 3, boxW - 12, boxH - 6);
            g2.fillRect(x0 + 3, y0 + 6, boxW - 6, boxH - 12);
            // 윗줄 하이라이트
            g2.setColor(light);
            g2.fillRect(x0 + 6, y0 + 3, boxW - 12, 2);

            // 숫자 찍기
            int x = x0 + 7;
            int y = y0 + 7;
            for (char c : t.toCharArray()) {
                if (c == ':') {
                    g2.setColor(Color.WHITE);
                    g2.fillRect(x, y + 2 * cell, cell, cell);
                    g2.fillRect(x, y + 4 * cell, cell, cell);
                    x += 2 * cell;
                } else {
                    String[] rows = DIGITS[c - '0'];
                    for (int r = 0; r < 7; r++) {
                        for (int col = 0; col < 5; col++) {
                            if (rows[r].charAt(col) == '1') {
                                g2.setColor(border);                                  // 그림자
                                g2.fillRect(x + col * cell + 1, y + r * cell + 1, cell, cell);
                                g2.setColor(Color.WHITE);
                                g2.fillRect(x + col * cell, y + r * cell, cell, cell);
                            }
                        }
                    }
                    x += 6 * cell;
                }
            }
            g2.dispose();
        }
    }

    // =====================================================
    //  15. 도트 말풍선
    // =====================================================

    /** fonts 폴더에 ttf/otf 폰트가 있으면 말풍선 글꼴로 써요 (도트 폰트 추천) */
    static Font loadBubbleFont() {
        try {
            File[] fonts = new File(appFolder(), "fonts").listFiles((dir, name) -> {
                String n = name.toLowerCase();
                return n.endsWith(".ttf") || n.endsWith(".otf");
            });
            if (fonts != null && fonts.length > 0) {
                Arrays.sort(fonts);
                return Font.createFont(Font.TRUETYPE_FONT, fonts[0]).deriveFont(Font.PLAIN, 16f);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;   // 없으면 기본 글꼴
    }

    static class BubblePanel extends JPanel {
        static final Color INK = new Color(60, 50, 40);          // 테두리/글자 색
        static final Color PAPER = new Color(255, 252, 225);     // 말풍선 안쪽 색
        static final int B = 3;                                  // 테두리 두께 (도트 한 칸)
        static final int PAD_X = 12, PAD_Y = 9, TAIL = 9;        // 안쪽 여백, 꼬리 높이

        final Font font;
        final boolean pixelFont;
        String[] lines = { "" };
        int tailX = 40;               // 꼬리 위치
        boolean tailUp = false;       // true면 꼬리가 위로 (말풍선이 펫 아래에 있을 때)

        BubblePanel() {
            setOpaque(false);
            Font custom = loadBubbleFont();
            pixelFont = custom != null;
            font = pixelFont ? custom : new Font("맑은 고딕", Font.PLAIN, 14);
        }

        void setText(String text) {
            lines = text.split("\n", -1);
            revalidate();
        }

        void setTail(int x, boolean up) {
            tailX = Math.max(21, Math.min(x, getWidth() - 21));
            tailUp = up;
            repaint();
        }

        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(font);
            int w = 0;
            for (String l : lines) w = Math.max(w, fm.stringWidth(l));
            int boxW = w + 4 + 2 * (B + PAD_X);
            int boxH = lines.length * fm.getHeight() + 2 * (B + PAD_Y);
            return new Dimension(boxW, boxH + TAIL);
        }

        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            clearTransparent(g2, this);

            int w = getWidth();
            int h = getHeight();

            // 1) 말풍선 모양 (도트라서 안티앨리어싱 끄기)
            Graphics2D shape = (Graphics2D) g2.create();
            shape.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            if (tailUp) {                       // 꼬리를 위로: 그림을 위아래 뒤집어서 그려요
                shape.translate(0, h);
                shape.scale(1, -1);
            }
            drawShape(shape, w, h - TAIL);
            shape.dispose();

            // 2) 글자
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    pixelFont ? RenderingHints.VALUE_TEXT_ANTIALIAS_OFF : RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setFont(font);
            g2.setColor(INK);
            FontMetrics fm = g2.getFontMetrics();
            int y = (tailUp ? TAIL : 0) + B + PAD_Y + fm.getAscent();
            for (String line : lines) {
                g2.drawString(line, B + PAD_X + 2, y);
                y += fm.getHeight();
            }
            g2.dispose();
        }

        /** 계단 모서리 네모 + 계단 꼬리 (H = 꼬리를 뺀 네모 높이) */
        void drawShape(Graphics2D g, int w, int H) {
            // 테두리 (모서리를 한 칸씩 깎아서 도트 느낌)
            g.setColor(INK);
            g.fillRect(B, 0, w - 2 * B, H);
            g.fillRect(0, B, w, H - 2 * B);
            // 안쪽
            g.setColor(PAPER);
            g.fillRect(2 * B, B, w - 4 * B, H - 2 * B);
            g.fillRect(B, 2 * B, w - 2 * B, H - 4 * B);

            // 꼬리: 테두리 4줄 + 안쪽 3줄 (점점 좁아지는 계단)
            for (int i = 0; i < 4; i++) {
                int tw = 24 - 6 * i;
                g.setColor(INK);
                g.fillRect(tailX - tw / 2, H - B + i * B, tw, B);
            }
            for (int i = 0; i < 3; i++) {
                int iw = 18 - 6 * i;
                g.setColor(PAPER);
                g.fillRect(tailX - iw / 2, H - B + i * B, iw, B);
            }
        }
    }
}
