package com.mailapp.client.ui.theme;

import org.junit.jupiter.api.Test;

import javax.swing.*;
import java.awt.*;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class DatePickerTest {
    @Test
    void calendarNavigationSelectionAndClearWorkInBothThemes() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            boolean original = Theme.isDark();
            try {
                for (boolean dark : new boolean[]{false, true}) {
                    Theme.setDark(dark);
                    DatePicker picker = new DatePicker("Từ ngày");
                    assertEquals("", picker.getFilterValue());
                    picker.setDate(LocalDate.of(2023, 12, 15));
                    JPopupMenu calendar = picker.createCalendarPopup();
                    findButton(calendar, "Tháng sau").doClick(0);
                    findButton(calendar, "Tháng sau").doClick(0);
                    findButton(calendar, "29/02/2024").doClick(0);
                    assertEquals(LocalDate.of(2024, 2, 29), picker.getDate());
                    assertEquals("2024-02-29", picker.getFilterValue());
                    assertEquals("29/02/2024", ((JButton) picker.getComponent(0)).getText());

                    calendar = picker.createCalendarPopup();
                    findButton(calendar, "Năm sau").doClick(0);
                    assertNull(findButton(calendar, "29/02/2025"));
                    findButton(calendar, "28/02/2025").doClick(0);
                    assertEquals("2025-02-28", picker.getFilterValue());

                    findButton(picker.createCalendarPopup(), "Hôm nay").doClick(0);
                    assertEquals(LocalDate.now(), picker.getDate());
                    findButton(picker.createCalendarPopup(), "Xóa ngày").doClick(0);
                    assertNull(picker.getDate());
                    assertEquals("", picker.getFilterValue());
                    assertEquals("Chọn ngày", ((JButton) picker.getComponent(0)).getText());
                }
            } finally {
                Theme.setDark(original);
            }
        });
    }

    private static JButton findButton(Container container, String name) {
        for (Component child : container.getComponents()) {
            if (child instanceof JButton button && name.equals(button.getAccessibleContext().getAccessibleName())) {
                return button;
            }
            if (child instanceof Container nested) {
                JButton match = findButton(nested, name);
                if (match != null) return match;
            }
        }
        return null;
    }
}
