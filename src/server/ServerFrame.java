package server;

import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.IOException;
import java.util.List;

import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;

// 서버 화면
public class ServerFrame extends JFrame {

	private JPanel contentPane;
	private JButton startButton;
	private JButton stopButton;
	private JLabel statusLabel;
	private JLabel countLabel;
	private JTable table;
	private DefaultTableModel tableModel;
	private JTextArea logArea;
	private DefaultTableModel rankingModel; // 방별 점수 순위

	private GameServer server;

	public static void main(String[] args) {
		new ServerFrame();
	}

	public ServerFrame() {
		setTitle("NetJam 서버");
		setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
		setBounds(100, 100, 640, 700);
		contentPane = new JPanel();
		setContentPane(contentPane);
		contentPane.setLayout(null);

		startButton = new JButton("서버 시작");
		startButton.addActionListener(new ActionListener() {
			public void actionPerformed(ActionEvent e) {
				startServer();
			}
		});
		startButton.setBounds(15, 15, 110, 28);
		contentPane.add(startButton);

		stopButton = new JButton("서버 중지");
		stopButton.setEnabled(false);
		stopButton.addActionListener(new ActionListener() {
			public void actionPerformed(ActionEvent e) {
				stopServer();
			}
		});
		stopButton.setBounds(135, 15, 110, 28);
		contentPane.add(stopButton);

		// 중지됨 (포트...)
		statusLabel = new JLabel("중지됨 (포트 " + GameServer.CONTROL_PORT + " / " + GameServer.GAME_PORT + ")");
		statusLabel.setBounds(260, 15, 350, 28);
		contentPane.add(statusLabel);
		
		// 접속자 0/4
		countLabel = new JLabel("접속자 0 / " + GameServer.MAX_PLAYERS);
		countLabel.setBounds(15, 55, 300, 20);
		contentPane.add(countLabel);
		
		// JTable, DefaultTableModel, JScrollPane 
		// 접속자(방장, ID, 닉네임, 악기, 준비)를 표로 보여주려고 사용. 
		// 접속자 표, 갱신은 showPlayers()에서 (외부 도움: JTable, DefaultTableModel, JScrollPane)
		tableModel = new DefaultTableModel(new Object[][] {}, new String[] { "방장", "ID", "닉네임", "악기", "준비" });
		table = new JTable(tableModel);
		JScrollPane tableScroll = new JScrollPane(table);
		tableScroll.setBounds(15, 80, 595, 120);
		contentPane.add(tableScroll);
		
		// 로그 
		JLabel logLabel = new JLabel("로그");
		logLabel.setBounds(15, 210, 100, 20);
		contentPane.add(logLabel);
		// 로그 띄우는 곳 
		logArea = new JTextArea();
		logArea.setEditable(false);
		JScrollPane logScroll = new JScrollPane(logArea);
		logScroll.setBounds(15, 235, 595, 230);
		contentPane.add(logScroll);

		JLabel rankingLabel = new JLabel("팀별 최고 기록 순위 (총점 = 개인 점수 합 + 팀 점수, 같은 팀은 최고 기록만)");
		rankingLabel.setBounds(15, 475, 595, 20);
		contentPane.add(rankingLabel);

		// 방별 점수 순위 표, 갱신은 showRanking()에서 (외부 도움(AI): 순위 기능 / JTable, DefaultTableModel, JScrollPane)
		rankingModel = new DefaultTableModel(new Object[][] {}, new String[] { "순위", "방", "참가자(개인점수)", "개인 합", "팀 점수", "총점" });
		JTable rankingTable = new JTable(rankingModel);
		JScrollPane rankingScroll = new JScrollPane(rankingTable);
		rankingScroll.setBounds(15, 500, 595, 150);
		contentPane.add(rankingScroll);
		
		setVisible(true);
	}
	
	
	// 서버 시작 함수 
	private void startServer() {
		server = new GameServer(this);
		rankingModel.setRowCount(0); // 새로 시작하면 순위도 처음부터
		try {
			server.start();
		} catch (IOException e) {
			// 서버 시작 실패 알림 창 (외부 도움: JOptionPane)
			JOptionPane.showMessageDialog(this, "서버 시작 실패 (포트가 이미 사용 중일 수 있음)\n" + e.getMessage());
			return;
		}
		startButton.setEnabled(false);
		stopButton.setEnabled(true);
		statusLabel.setText("실행 중  IP " + GameServer.getLocalIp() + " (포트 " + GameServer.CONTROL_PORT + " / " + GameServer.GAME_PORT + ")");
	}
	
	// 서버 꺼지는 함수
	private void stopServer() {
		server.stop();
		startButton.setEnabled(true);
		stopButton.setEnabled(false);
		statusLabel.setText("중지됨 (포트 " + GameServer.CONTROL_PORT + " / " + GameServer.GAME_PORT + ")");
	}

	// 로그 칸에 한 줄 추가, 화면 변경은 EDT에서 (외부 도움: invokeLater, 람다)
	public void addLog(String text) {
		SwingUtilities.invokeLater(() -> {
			logArea.append(text + "\n"); // 로그 칸 맨 끝에 붙이기
			logArea.setCaretPosition(logArea.getDocument().getLength()); // 맨 아래로 자동 스크롤
		});
	}

	// 방별 점수 순위 표 갱신, 화면 변경은 EDT에서 (외부 도움: invokeLater, 람다, DefaultTableModel)
	public void showRanking(List<Object[]> rows) {
		SwingUtilities.invokeLater(() -> {
			rankingModel.setRowCount(0); // 기존 줄 모두 지우기
			for (Object[] row : rows) {
				rankingModel.addRow(row); // 정렬된 순서대로 다시 채우기
			}
		});
	}

	// 접속자 표와 접속자 수 갱신, 화면 변경은 EDT에서 (외부 도움: invokeLater, 람다, DefaultTableModel)
	public void showPlayers(List<Object[]> rows) {
		SwingUtilities.invokeLater(() -> {
			tableModel.setRowCount(0); // 기존 줄 모두 지우기
			for (Object[] row : rows) {
				tableModel.addRow(row); // 지금 접속자로 다시 채우기
			}
			countLabel.setText("접속자 " + rows.size() + " / " + GameServer.MAX_PLAYERS); // 표의 줄 수 = 접속자 수
		});
	}
}
