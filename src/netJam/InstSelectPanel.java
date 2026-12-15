// 악기 선택 공용 패널
package netJam;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.util.Arrays;

import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;

import netJam.NoteCharts.Instrument;

final class InstSelectPanel extends JPanel {
	private final Instrument[] instruments = {Instrument.DRUM, Instrument.BASS, Instrument.KEYBOARD, Instrument.GUITAR};
	private final JLabel instrumentLabel = new JLabel("", JLabel.CENTER);
	private final JButton leftButton;
	private final JButton rightButton;
	private int selectedIndex;

	InstSelectPanel(Runnable onSelectionChanged) {
		setOpaque(false);
		setLayout(new BorderLayout(8, 0));
		instrumentLabel.setFont(new Font("Dialog", Font.BOLD, 22));
		instrumentLabel.setForeground(Color.BLACK);
		add(instrumentLabel, BorderLayout.CENTER);
		leftButton = arrowButton("left", () -> moveSelection(-1, onSelectionChanged));
		rightButton = arrowButton("right", () -> moveSelection(1, onSelectionChanged));
		add(leftButton, BorderLayout.WEST);
		add(rightButton, BorderLayout.EAST);
		updateInstrumentLabel();
	}

	void setSelectionEnabled(boolean enabled) {
		leftButton.setEnabled(enabled);
		rightButton.setEnabled(enabled);
	}

	Instrument getSelectedInstrument() {
		return selectedIndex < 0 ? null : instruments[selectedIndex];
	}

	void setSelectedInstrument(Instrument instrument) {
		selectedIndex = Arrays.asList(instruments).indexOf(instrument);
		updateInstrumentLabel();
	}

	private void moveSelection(int step, Runnable onSelectionChanged) {
		selectedIndex += step;
		if (selectedIndex < 0) {
			selectedIndex = instruments.length - 1;
		} else if (selectedIndex >= instruments.length) {
			selectedIndex = 0;
		}
		updateInstrumentLabel();
		onSelectionChanged.run();
	}

	private void updateInstrumentLabel() {
		Instrument instrument = getSelectedInstrument();
		if (instrument == null) {
			instrumentLabel.setText("악기 미선택");
			return;
		}
		switch (instrument) {
			case DRUM: instrumentLabel.setText("드럼 7키"); break;
			case GUITAR: instrumentLabel.setText("기타 6키"); break;
			case KEYBOARD: instrumentLabel.setText("키보드 8키"); break;
			case BASS: instrumentLabel.setText("베이스 4키"); break;
		}
	}

	private static JButton arrowButton(String direction, Runnable onClick) {
		ImageIcon basic = new ImageIcon(Main.class.getResource("images/" + direction + "ButtonBasic.png"));
		ImageIcon hover = new ImageIcon(Main.class.getResource("images/" + direction + "ButtonEntered.png"));
		JButton arrowButton = new JButton(basic);
		arrowButton.setRolloverIcon(hover);
		arrowButton.setPreferredSize(new Dimension(60, 60));
		arrowButton.setContentAreaFilled(false);
		arrowButton.setBorderPainted(false);
		arrowButton.addActionListener(e -> onClick.run());
		return arrowButton;
	}
}
