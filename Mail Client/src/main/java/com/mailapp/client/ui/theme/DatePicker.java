package com.mailapp.client.ui.theme;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;

/** Optional, date-only input with a lightweight Swing calendar. */
public final class DatePicker extends JPanel {
    private static final DateTimeFormatter DISPLAY_FORMAT = DateTimeFormatter.ofPattern("dd/MM/uuuu");
    private final String fieldLabel;
    private final JButton trigger;
    private LocalDate date;

    public DatePicker(String fieldLabel) {
        super(new BorderLayout());
        this.fieldLabel = fieldLabel;
        setOpaque(false);
        trigger = Theme.secondaryButton("00/00/0000", AppIcons.vectorIcon(AppIcons.Glyph.CALENDAR, 16, Theme.textSecondary()));
        trigger.setFont(Theme.fontRegular());
        trigger.setHorizontalTextPosition(SwingConstants.LEFT);
        Dimension dateSize = trigger.getPreferredSize();
        updateTrigger();
        Dimension emptySize = trigger.getPreferredSize();
        trigger.setPreferredSize(new Dimension(Math.max(dateSize.width, emptySize.width),
                Math.max(dateSize.height, emptySize.height)));
        trigger.addActionListener(e -> createCalendarPopup().show(trigger, 0, trigger.getHeight()));
        add(trigger, BorderLayout.CENTER);
    }

    public LocalDate getDate() {
        return date;
    }

    public void setDate(LocalDate value) {
        if (value != null && (value.getYear() < 1 || value.getYear() > 9999)) {
            throw new IllegalArgumentException("Năm phải từ 1 đến 9999.");
        }
        date = value;
        updateTrigger();
    }

    public String getFilterValue() {
        return date == null ? "" : date.toString();
    }

    private void updateTrigger() {
        String text = date == null ? "Chọn ngày" : DISPLAY_FORMAT.format(date);
        trigger.setText(text);
        trigger.setToolTipText(fieldLabel + " (dd/MM/yyyy)");
        trigger.getAccessibleContext().setAccessibleName(fieldLabel + ": " + text);
    }

    JPopupMenu createCalendarPopup() {
        JPopupMenu popup = new JPopupMenu();
        popup.setBorder(BorderFactory.createLineBorder(Theme.border()));
        popup.add(new CalendarPanel(popup));
        return popup;
    }

    private final class CalendarPanel extends JPanel {
        private final JPopupMenu popup;
        private final JLabel heading = new JLabel("", SwingConstants.CENTER);
        private final JPanel days = new JPanel(new GridLayout(7, 7, 3, 3));
        private final JButton previousYear = navigationButton("«", "Năm trước", -12);
        private final JButton previousMonth = navigationButton("‹", "Tháng trước", -1);
        private final JButton nextMonth = navigationButton("›", "Tháng sau", 1);
        private final JButton nextYear = navigationButton("»", "Năm sau", 12);
        private final LocalDate today = LocalDate.now();
        private YearMonth month = YearMonth.from(date == null ? today : date);

        private CalendarPanel(JPopupMenu popup) {
            super(new BorderLayout(0, Theme.SP_2));
            this.popup = popup;
            setBackground(Theme.bgSurface());
            setBorder(new EmptyBorder(Theme.SP_2, Theme.SP_2, Theme.SP_2, Theme.SP_2));

            JPanel header = new JPanel(new BorderLayout(Theme.SP_1, 0));
            header.setOpaque(false);
            heading.setFont(Theme.fontBold());
            heading.setForeground(Theme.textPrimary());
            header.add(navigationGroup(previousYear, previousMonth), BorderLayout.WEST);
            header.add(heading, BorderLayout.CENTER);
            header.add(navigationGroup(nextMonth, nextYear), BorderLayout.EAST);
            add(header, BorderLayout.NORTH);

            days.setOpaque(false);
            add(days, BorderLayout.CENTER);

            JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, Theme.SP_2, 0));
            footer.setOpaque(false);
            JButton clear = Theme.secondaryButton("Xóa ngày", null);
            clear.addActionListener(e -> choose(null));
            JButton current = Theme.primaryButton("Hôm nay", null);
            current.addActionListener(e -> choose(today));
            footer.add(clear);
            footer.add(current);
            add(footer, BorderLayout.SOUTH);

            refreshMonth();
        }

        private JPanel navigationGroup(JButton first, JButton second) {
            JPanel group = new JPanel(new GridLayout(1, 2, 3, 0));
            group.setOpaque(false);
            group.add(first);
            group.add(second);
            return group;
        }

        private JButton navigationButton(String text, String description, int delta) {
            JButton button = Theme.secondaryButton(text, null);
            button.setBorder(new EmptyBorder(5, 8, 5, 8));
            button.setToolTipText(description);
            button.getAccessibleContext().setAccessibleName(description);
            button.addActionListener(e -> {
                month = month.plusMonths(delta);
                refreshMonth();
            });
            return button;
        }

        private void refreshMonth() {
            heading.setText("Tháng " + month.getMonthValue() + " / " + month.getYear());
            previousYear.setEnabled(month.getYear() > 1);
            previousMonth.setEnabled(!month.equals(YearMonth.of(1, 1)));
            nextMonth.setEnabled(!month.equals(YearMonth.of(9999, 12)));
            nextYear.setEnabled(month.getYear() < 9999);
            days.removeAll();
            for (String weekday : new String[]{"T2", "T3", "T4", "T5", "T6", "T7", "CN"}) {
                JLabel label = new JLabel(weekday, SwingConstants.CENTER);
                label.setFont(Theme.fontTiny());
                label.setForeground(Theme.textSecondary());
                days.add(label);
            }
            int offset = month.atDay(1).getDayOfWeek().getValue() - 1;
            for (int cell = 0; cell < 42; cell++) {
                int day = cell - offset + 1;
                if (day < 1 || day > month.lengthOfMonth()) {
                    days.add(new JLabel());
                    continue;
                }
                LocalDate value = month.atDay(day);
                boolean selected = value.equals(date);
                JButton button = selected ? Theme.primaryButton(String.valueOf(day), null)
                        : Theme.secondaryButton(String.valueOf(day), null);
                button.setBorder(new EmptyBorder(5, 0, 5, 0));
                button.setPreferredSize(new Dimension(36, 30));
                if (!selected && value.equals(today)) button.setForeground(Theme.primaryText());
                button.getAccessibleContext().setAccessibleName(DISPLAY_FORMAT.format(value));
                button.setToolTipText(DISPLAY_FORMAT.format(value));
                button.addActionListener(e -> choose(value));
                days.add(button);
            }
            days.revalidate();
            days.repaint();
        }

        private void choose(LocalDate value) {
            setDate(value);
            popup.setVisible(false);
        }
    }
}
