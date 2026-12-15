package netJam;

import java.awt.*;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import netJam.NoteCharts.Instrument;
import protocol.*;
import server.GameServer;

final class MultiplayerPanel extends JPanel {
	private static final int REQUEST_TIMEOUT_MS = 5000;
	private final NetJam netJam;
	private final CardLayout cards = new CardLayout();
	private final JTextField serverAddressTextField = new JTextField("localhost", 25);
	private final JTextField roomNameTextField = new JTextField(25);
	private final JTextField playerNameTextField = new JTextField(25);
	private final JTextField playerIdTextField = new JTextField(25);
	private final JLabel errorLabel = new JLabel(" ");
	private final JPanel lobbyPanel;
	private final JLabel roomNumberLabel = new JLabel();
	private final JLabel roomTitleLabel = new JLabel();
	private final JLabel participantCountLabel = new JLabel();
	private final JLabel readyCountLabel = new JLabel();
	private final JLabel lobbyErrorLabel = new JLabel(" ");
	private final JButton readyButton = new JButton("준비하기");
	private final InstSelectPanel instrumentSelectPanel = new InstSelectPanel(() -> queueInstrumentSelection());
	private final JButton startButton = new JButton("게임 시작");
	private final JLabel[] participantNameLabels = new JLabel[GameServer.MAX_PLAYERS];
	private final JLabel[] participantStatusLabels = new JLabel[GameServer.MAX_PLAYERS];
	private final JList<RoomInfo> roomList = new JList<>();
	private String serverAddress = "";
	private Socket connection;
	private Socket gameConnection;
	private ExecutorService noteSender;
	private ObjectOutputStream lobbyOutput;
	private PlayerInfo localPlayer;
	private Msg pendingLobbyRequest;
	private String selectedInstrument;
	private boolean canStartFromRoomState;
	private Game preparedGame;
	private SongEndMsg pendingSongEnd;
	private Timer startTimer;

	MultiplayerPanel(NetJam netJam) {
		this.netJam = netJam;
		instrumentSelectPanel.setSelectedInstrument(null);
		setLayout(cards);
		add(createRoomPanel(), "create");
		lobbyPanel = createLobbyPanel();
		add(lobbyPanel, "lobby");
	}

	void showCreateRoom() {
		closeConnection();
		roomList.setListData(new RoomInfo[0]);
		serverAddress = "";
		errorLabel.setText(" ");
		cards.show(this, "create");
		sendRequest(new Msg(MsgType.ROOM_LIST_REQ, null));
	}

	private JPanel createRoomPanel() {
		JPanel pagePanel = new JPanel(new BorderLayout(0, 16));
		JButton backButton = new JButton("메인 메뉴");
		backButton.addActionListener(e -> {
			closeConnection();
			netJam.enterMain();
		});
		pagePanel.add(headerPanel("멀티플레이", backButton), BorderLayout.NORTH);

		JPanel centerPanel = new JPanel();
		centerPanel.setLayout(new BoxLayout(centerPanel, BoxLayout.Y_AXIS));
		JPanel roomSelectionPanel = new JPanel(new GridLayout(1, 2, 20, 0));
		roomSelectionPanel.add(openRooms());
		JPanel formPanel = new JPanel();
		formPanel.setLayout(new BorderLayout(0, 18));
		formPanel.add(new JLabel("접속 정보"), BorderLayout.NORTH);

		JPanel roomMakePanel = new JPanel(new GridLayout(2, 2, 0, 14));
		roomMakePanel.add(formFieldPanel("서버 주소", serverAddressTextField));
		roomMakePanel.add(formFieldPanel("닉네임", playerNameTextField));
		roomMakePanel.add(formFieldPanel("ID", playerIdTextField));
		roomMakePanel.add(formFieldPanel("방 이름", roomNameTextField));
		formPanel.add(roomMakePanel, BorderLayout.CENTER);

		JButton createRoomButton = new JButton("방 만들기");
		createRoomButton.addActionListener(e -> {
			String name = roomNameTextField.getText().trim();
			if (name.isEmpty() || name.length() > 24) {
				errorLabel.setText("방 이름을 1~24자로 입력해 주세요.");
				roomNameTextField.requestFocusInWindow();
				return;
			}
			if (hasPlayerInfo()) {
				sendRequest(new RoomCreateMsg(playerIdTextField.getText().trim(), playerNameTextField.getText().trim(), name));
			}
		});
		roomNameTextField.addActionListener(e -> createRoomButton.doClick());
		JPanel actionPanel = new JPanel(new BorderLayout(12, 0));
		actionPanel.add(errorLabel, BorderLayout.CENTER);
		actionPanel.add(createRoomButton, BorderLayout.EAST);

		formPanel.add(actionPanel, BorderLayout.SOUTH);
		roomSelectionPanel.add(formPanel);
		roomSelectionPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, roomSelectionPanel.getPreferredSize().height));
		centerPanel.add(roomSelectionPanel);
		pagePanel.add(centerPanel, BorderLayout.CENTER);
		return pagePanel;
	}

	private JPanel openRooms() {
		JPanel roomListPanel = new JPanel();
		roomListPanel.setLayout(new BorderLayout(0, 18));
		roomListPanel.add(new JLabel("열린 방"), BorderLayout.NORTH);

		roomList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
		roomList.setCellRenderer(new DefaultListCellRenderer() {
			@Override
			public Component getListCellRendererComponent(JList<?> list, Object value, int index,
					boolean isSelected, boolean cellHasFocus) {
				RoomInfo room = (RoomInfo) value;
				String label = room.getTitle() + "  " + room.getPlayerCount() + " / " + room.getMaxPlayers() + "명";
				return super.getListCellRendererComponent(list, label, index, isSelected, cellHasFocus);
			}
		});
		JScrollPane roomScrollPane = new JScrollPane(roomList);
		roomListPanel.add(roomScrollPane, BorderLayout.CENTER);

		JButton joinButton = new JButton("입장하기");
		joinButton.setEnabled(false);
		roomList.addListSelectionListener(e -> joinButton.setEnabled(!roomList.isSelectionEmpty()));
		joinButton.addActionListener(e -> {
			RoomInfo selectedRoom = roomList.getSelectedValue();
			if (!serverAddress.equals(serverAddressTextField.getText().trim())) {
				errorLabel.setText("현재 서버 주소에서 방 목록을 새로고침해 주세요.");
				return;
			}
			if (selectedRoom != null && hasPlayerInfo()) {
				sendRequest(new RoomJoinMsg(MsgType.ROOM_JOIN, playerIdTextField.getText().trim(),
						playerNameTextField.getText().trim(), selectedRoom.getRoomId()));
			}
		});
		JButton refreshButton = new JButton("새로고침");
		refreshButton.addActionListener(e -> sendRequest(new Msg(MsgType.ROOM_LIST_REQ, null)));
		JPanel roomPanel = new JPanel(new BorderLayout(12, 0));
		roomPanel.add(refreshButton, BorderLayout.WEST);
		roomPanel.add(joinButton, BorderLayout.EAST);
		roomListPanel.add(roomPanel, BorderLayout.SOUTH);
		return roomListPanel;
	}

	private boolean hasPlayerInfo() {
		if (playerIdTextField.getText().isBlank() || playerNameTextField.getText().isBlank()) {
			errorLabel.setText("ID와 닉네임을 입력해 주세요.");
			return false;
		}
		if (playerIdTextField.getText().contains("|")) {
			errorLabel.setText("ID에 | 문자를 사용할 수 없어요.");
			return false;
		}
		return true;
	}

	// 방 생성, 입장, 목록 조회 요청을 별도 스레드에서 send
	private void sendRequest(Msg request) {
		if (connection != null) return;
		String address = serverAddressTextField.getText().trim();
		if (address.isEmpty()) {
			errorLabel.setText("서버 주소를 입력해 주세요.");
			return;
		}

		Socket socket = new Socket();
		connection = socket;
		errorLabel.setText("서버 응답을 기다리는 중...");
		Thread receiver = new Thread(new Runnable() {
			@Override
			public void run() {
				receiveResponses(socket, address, request);
			}
		});
		receiver.start();
	}

	//멀티 대기방 내 일반 Msg클래스 통신
	private void receiveResponses(Socket socket, String address, Msg request) {
		try (socket) {
			socket.connect(new InetSocketAddress(address, GameServer.CONTROL_PORT), REQUEST_TIMEOUT_MS);
			socket.setSoTimeout(REQUEST_TIMEOUT_MS);
			ObjectOutputStream output = new ObjectOutputStream(socket.getOutputStream());
			output.flush();
			ObjectInputStream input = new ObjectInputStream(socket.getInputStream());
			output.writeObject(request);
			output.flush();

			Msg response = (Msg) input.readObject();
			if (response instanceof ErrorMsg) {
				reportFailure(socket, ((ErrorMsg) response).getReason());
				return;
			}
			if (MsgType.ROOM_LIST_REQ.equals(request.getType()) && response instanceof RoomListMsg) {
				RoomInfo[] rooms = ((RoomListMsg) response).getRooms().toArray(new RoomInfo[0]);
				SwingUtilities.invokeLater(() -> {
					if (connection != socket) return;
					closeConnection();
					serverAddress = address;
					roomList.setListData(rooms);
					errorLabel.setText(rooms.length == 0 ? "열린 방이 없어요." : " ");
				});
				return;
			}
			if (MsgType.ROOM_LIST_REQ.equals(request.getType()) || response == null
					|| !MsgType.ROOM_JOIN_OK.equals(((Msg) response).getType())) {
				reportFailure(socket, "서버의 방 응답을 확인할 수 없어요.");
				return;
			}

			while (!socket.isClosed()) {
				Msg message = (Msg) input.readObject();
				if (message instanceof RoomStateMsg) {
					socket.setSoTimeout(0);
//스윙 이벤트 처리 스레드에 예약(AI 도움)
					SwingUtilities.invokeLater(() -> {
						if (connection != socket) return;
						lobbyOutput = output;
						showLobby((RoomStateMsg) message, request.getUserId());
					});
				} else if (message instanceof ErrorMsg) {
//스윙 이벤트 처리 스레드에 예약(AI 도움)
					SwingUtilities.invokeLater(() -> {
						if (connection == socket) showLobbyError((ErrorMsg) message);
					});
				} else if (message instanceof GameLoadMsg) {
//스윙 이벤트 처리 스레드에 예약(AI 도움)
					SwingUtilities.invokeLater(() -> {
						if (connection == socket) beginGameLoading(address, request.getUserId(), (GameLoadMsg) message);
					});
				} else if (message instanceof PlaySyncMsg) {
					long startTime = ((PlaySyncMsg) message).getTargetTime();
//스윙 이벤트 처리 스레드에 예약(AI 도움)
					SwingUtilities.invokeLater(() -> {
						if (connection == socket) scheduleGameStart(startTime);
					});
				} else if (message instanceof GameResultMsg) {
//스윙 이벤트 처리 스레드에 예약(AI 도움)
					SwingUtilities.invokeLater(() -> {
						if (connection != socket || gameConnection == null) return;
						closeGameConnection();
						canStartFromRoomState = false;
						updateLobbyButtons();
						netJam.showMultiplayerResult((GameResultMsg) message, request.getUserId());
					});
				}
			}
		} catch (IOException | ClassNotFoundException e) {
			reportFailure(socket, "서버에 연결할 수 없거나 연결이 끊겼어요.");
		}
	}

	//게임 시작 전 준비
	private void beginGameLoading(String address, String userId, GameLoadMsg load) {
		if (gameConnection != null) return;
		Socket socket = new Socket();
		gameConnection = socket;
		pendingLobbyRequest = null;
		selectedInstrument = null;
		restoreConfirmedInstrument();
		lobbyErrorLabel.setText("게임을 불러오는 중...");
		updateLobbyButtons();

		Thread noteReceiver = new Thread(() -> runGameConnection(socket, address, userId, load), "note-receiver");
		noteReceiver.start();
	}

	//게임 중 노트 판정 문자열로 통신
	private void runGameConnection(Socket socket, String address, String userId, GameLoadMsg load) {
		try (socket) {
			socket.connect(new InetSocketAddress(address, GameServer.GAME_PORT), REQUEST_TIMEOUT_MS);
			socket.setSoTimeout(REQUEST_TIMEOUT_MS);
			socket.setTcpNoDelay(true);
			BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
			BufferedWriter output = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
			output.write(MsgType.CONN + "|" + userId + "\n");
			output.flush();
			if (!MsgType.CONN_OK.equals(input.readLine())) {
				throw new IOException("노트 서버가 연결을 승인하지 않았어요.");
			}
			socket.setSoTimeout(0);

			Game loadedGame = netJam.prepareMultiplayerGame(load, userId,
					(judgement, baseScore) -> queueNoteJudgement(socket, output, userId, judgement, baseScore));
//스윙 이벤트 처리 스레드에 예약(AI 도움)
			SwingUtilities.invokeLater(() -> {
				if (gameConnection != socket || socket.isClosed()) {
					loadedGame.close();
					return;
				}
// 노트 판정을 전용 송신 스레드 하나에서 요청 순서대로 서버에 전송(AI 도움)
				noteSender = Executors.newSingleThreadExecutor(task -> {
					Thread thread = new Thread(task, "note-sender");
					return thread;
				});
				preparedGame = loadedGame;
				lobbyErrorLabel.setText("다른 참가자의 로드를 기다리는 중...");
				sendControlRequest(new Msg(MsgType.LOAD_DONE, userId));
			});

			String line;
			while ((line = input.readLine()) != null) {
				String[] fields = line.split("\\|", -1);
				if (fields.length == 3 && MsgType.SYNC_STATUS.equals(fields[0]) && "Miss".equals(fields[2])) {
					String missedUserId = fields[1];
//스윙 이벤트 처리 스레드에 예약(AI 도움)
					SwingUtilities.invokeLater(() -> {
						if (gameConnection == socket) loadedGame.flashMiss(missedUserId);
					});
				}
			}
			boolean finishedSending;
			synchronized (socket) {
				finishedSending = socket.isOutputShutdown();
			}
			if (finishedSending) {
//스윙 이벤트 처리 스레드에 예약(AI 도움)
				SwingUtilities.invokeLater(() -> {
					if (gameConnection == socket && pendingSongEnd != null) sendControlRequest(pendingSongEnd);
				});
			} else {
				reportGameFailure(socket, "노트 서버 연결이 끊겼어요.");
			}
		} catch (IOException e) {
			reportGameFailure(socket, "노트 서버에 연결할 수 없어요.");
		} catch (IllegalArgumentException | IllegalStateException e) {
			reportGameFailure(socket, e.getMessage());
		}
	}

	private void queueNoteJudgement(Socket socket, BufferedWriter output, String userId,
			String judgement, int baseScore) {
		if (gameConnection != socket || socket.isClosed() || noteSender == null || noteSender.isShutdown()) return;

		String line = MsgType.NOTE_JUDGE + "|" + userId + "|" + judgement + "|" + baseScore;
		noteSender.execute(() -> {
			try {
				output.write(line + "\n");
				output.flush();
			} catch (IOException e) {
				reportGameFailure(socket, "노트 판정을 서버에 보내지 못했어요.");
				closeSocket(socket);
			}
		});
	}

	void finishNoteSending(Game finishedGame) {
		Socket socket = gameConnection;
		if (socket == null || noteSender == null || noteSender.isShutdown()) return;
		pendingSongEnd = finishedGame.createSongEnd(localPlayer.getUserId());
		// 마지막 판정 뒤에 송신을 닫고, 서버가 판정을 모두 읽어 연결을 닫으면 SONG_END
		noteSender.execute(() -> {
			try {
				synchronized (socket) {
					socket.shutdownOutput();
				}
			} catch (IOException e) {
				reportGameFailure(socket, "노트 전송을 마치지 못했어요.");
				closeSocket(socket);
			}
		});
		noteSender.shutdown();
	}

	// 서버가 보낸 시작 시각까지 남은 시간으로 타이머를 설정
	private void scheduleGameStart(long startTime) {
		Socket socket = gameConnection;
		if (socket == null || socket.isClosed() || preparedGame == null || startTimer != null) return;

		lobbyErrorLabel.setText("잠시 후 게임이 시작돼요.");
		int delay = (int) Math.max(0, startTime - System.currentTimeMillis());
		startTimer = new Timer(delay, e -> {
			if (gameConnection != socket || socket.isClosed()) return;
			Game loadedGame = preparedGame;
			preparedGame = null;
			netJam.startMultiplayerGame(loadedGame);
		});
		startTimer.setRepeats(false);
		startTimer.start();
	}

	private void reportGameFailure(Socket socket, String reason) {
		SwingUtilities.invokeLater(() -> {
			if (gameConnection != socket) return;
			if (startTimer != null) {
				showCreateRoom();
				netJam.returnToMultiplayer();
				errorLabel.setText(reason);
				return;
			}
			lobbyErrorLabel.setText(reason);
		});
	}

	private void closeGameConnection() {
		if (startTimer != null) startTimer.stop();
		startTimer = null;
		if (preparedGame != null) preparedGame.close();
		preparedGame = null;
		pendingSongEnd = null;
		Socket socket = gameConnection;
		gameConnection = null;
		closeSocket(socket);
		if (noteSender != null) noteSender.shutdownNow();
		noteSender = null;
	}

	private void queueInstrumentSelection() {
		if (localPlayer == null) return;
		selectedInstrument = instrumentSelectPanel.getSelectedInstrument().name();
		lobbyErrorLabel.setText(" ");
		sendSelectedInstrument();
	}

	private void sendSelectedInstrument() {
		if (selectedInstrument == null || pendingLobbyRequest != null || localPlayer == null) return;

		String inst = selectedInstrument;
		selectedInstrument = null;
		if (inst.equals(localPlayer.getInst())) {
			updateLobbyButtons();
			return;
		}
		sendLobbyRequest(new SelectInstMsg(localPlayer.getUserId(), inst));
	}

	private void showLobbyError(ErrorMsg error) {
		if (MsgType.GAME_ABORT.equals(error.getType())) {
			closeGameConnection();
			canStartFromRoomState = false;
		}
		if (pendingLobbyRequest instanceof SelectInstMsg && selectedInstrument == null) {
			restoreConfirmedInstrument();
		}
		pendingLobbyRequest = null;
		lobbyErrorLabel.setText(error.getReason());
		sendSelectedInstrument();
		updateLobbyButtons();
	}

	private void restoreConfirmedInstrument() {
		String inst = localPlayer == null ? null : localPlayer.getInst();
		for (Instrument instrument : Instrument.values()) {
			if (instrument.name().equals(inst)) {
				instrumentSelectPanel.setSelectedInstrument(instrument);
				return;
			}
		}
		instrumentSelectPanel.setSelectedInstrument(null);
	}

	private void sendLobbyRequest(Msg request) {
		if (lobbyOutput == null || pendingLobbyRequest != null) return;

		pendingLobbyRequest = request;
		lobbyErrorLabel.setText(" ");
		updateLobbyButtons();
		sendControlRequest(request);
	}

	private void sendControlRequest(Msg request) {
		Socket socket = connection;
		ObjectOutputStream output = lobbyOutput;
		Thread sender = new Thread(() -> {
			try {
				synchronized (output) {
					output.reset();
					output.writeObject(request);
					output.flush();
				}
			} catch (IOException e) {
				reportFailure(socket, "서버에 요청을 보내지 못했어요.");
			}
		});
		sender.start();
	}

	private void reportFailure(Socket socket, String reason) {
		SwingUtilities.invokeLater(() -> {
			if (connection != socket) return;
			if (localPlayer != null) {
				showCreateRoom();
				netJam.returnToMultiplayer();
			} else {
				closeConnection();
			}
			errorLabel.setText(reason);
		});
	}

	private void closeConnection() {
		Socket socket = connection;
		connection = null;
		lobbyOutput = null;
		localPlayer = null;
		pendingLobbyRequest = null;
		selectedInstrument = null;
		canStartFromRoomState = false;
		closeGameConnection();
		instrumentSelectPanel.setSelectedInstrument(null);
		lobbyErrorLabel.setText(" ");
		updateLobbyButtons();
		closeSocket(socket);
	}

	private static void closeSocket(Socket socket) {
		if (socket == null) return;
		try {
			socket.close();
		} catch (IOException ignored) {
		}
	}

	private JPanel createLobbyPanel() {
		int capacity = GameServer.MAX_PLAYERS;
		JPanel panel = new JPanel(new BorderLayout(0, 16));
		JButton leaveButton = new JButton("나가기");
		leaveButton.addActionListener(e -> showCreateRoom());
		JButton settingsButton = new JButton("방 설정");
		settingsButton.setEnabled(false);

		JPanel roomActionPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
		roomActionPanel.add(settingsButton);
		roomActionPanel.add(leaveButton);
		JPanel topPanel = new JPanel(new BorderLayout(0, 16));
		topPanel.add(headerPanel("멀티플레이 / 대기실", roomActionPanel), BorderLayout.NORTH);
		JPanel roomPanel = new JPanel();
		roomPanel.setLayout(new BorderLayout(18, 0));
		roomPanel.add(roomNumberLabel, BorderLayout.WEST);
		roomPanel.add(roomTitleLabel, BorderLayout.CENTER);
		topPanel.add(roomPanel, BorderLayout.CENTER);
		panel.add(topPanel, BorderLayout.NORTH);

		JPanel participantPanel = new JPanel();
		participantPanel.setLayout(new BorderLayout(0, 12));
		JPanel summaryPanel = new JPanel(new BorderLayout());
		summaryPanel.add(participantCountLabel, BorderLayout.WEST);
		participantPanel.add(summaryPanel, BorderLayout.NORTH);

		JPanel slotPanel = new JPanel(new GridLayout((capacity + 1) / 2, 2, 12, 10));
		for (int i = 0; i < capacity; i++) {
			participantNameLabels[i] = new JLabel();
			participantStatusLabels[i] = new JLabel();
			slotPanel.add(participantSlot(participantNameLabels[i], participantStatusLabels[i]));
		}
		JPanel slotAreaPanel = new JPanel(new BorderLayout());
		slotAreaPanel.add(slotPanel, BorderLayout.NORTH);
		participantPanel.add(slotAreaPanel, BorderLayout.CENTER);
		panel.add(participantPanel, BorderLayout.CENTER);

		readyButton.addActionListener(e ->
				sendLobbyRequest(new ReadyMsg(localPlayer.getUserId(), !localPlayer.isReady())));
		startButton.addActionListener(e ->
				sendLobbyRequest(new Msg(MsgType.GAME_START_REQ, localPlayer.getUserId())));
		updateLobbyButtons();
		JPanel instSelectionPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 0));
		instSelectionPanel.add(new JLabel("악기 선택"));
		instSelectionPanel.add(instrumentSelectPanel);

		JPanel footerPanel = new JPanel(new BorderLayout(12, 12));
		footerPanel.add(instSelectionPanel, BorderLayout.NORTH);
		footerPanel.add(readyCountLabel, BorderLayout.WEST);
		footerPanel.add(lobbyErrorLabel, BorderLayout.CENTER);
		JPanel controlPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
		startButton.setEnabled(false);
		controlPanel.add(readyButton);
		controlPanel.add(startButton);
		footerPanel.add(controlPanel, BorderLayout.EAST);
		panel.add(footerPanel, BorderLayout.SOUTH);
		return panel;
	}

	// 서버의 방 상태를 화면에 반영
	private void showLobby(RoomStateMsg room, String userId) {
		int capacity = GameServer.MAX_PLAYERS;
		int participantsCount = room.getPlayers().size();
		int readyCount = 0;
		boolean everyoneReady = participantsCount > 0;
		roomNumberLabel.setText("방 번호  " + room.getRoomId());
		roomTitleLabel.setText(room.getTitle());
		participantCountLabel.setText("참가자  " + participantsCount + " / " + capacity);
		localPlayer = null;
		for (int i = 0; i < participantsCount; i++) {
			PlayerInfo player = room.getPlayers().get(i);
			String nickname = player.getNickname();
			if (player.getUserId().equals(room.getHostId())) nickname += " (방장)";
			if (player.getUserId().equals(userId)) {
				nickname += " (나)";
				localPlayer = player;
			}
			if (player.isReady()) readyCount++;
			if (!player.isReady() || player.getInst() == null) everyoneReady = false;
			participantNameLabels[i].setText(nickname);
			String readyStatus = player.isReady() ? "준비 완료" : "준비 전";
			participantStatusLabels[i].setText(instrumentName(player.getInst()) + " · " + readyStatus);
		}
		for (int i = participantsCount; i < capacity; i++) {
			participantNameLabels[i].setText("참가자 기다리는 중");
			participantStatusLabels[i].setText("");
		}
		readyCountLabel.setText("준비 완료  " + readyCount + " / " + participantsCount);
		canStartFromRoomState = everyoneReady && userId.equals(room.getHostId());
		if (localPlayer != null && lobbyRequestApplied()) pendingLobbyRequest = null;
		sendSelectedInstrument();
		updateLobbyButtons();
		if (!lobbyPanel.isVisible()) cards.show(this, "lobby");
	}

	private boolean lobbyRequestApplied() {
		if (pendingLobbyRequest instanceof SelectInstMsg) {
			return ((SelectInstMsg) pendingLobbyRequest).getInst().equals(localPlayer.getInst());
		}
		if (pendingLobbyRequest instanceof ReadyMsg) {
			return ((ReadyMsg) pendingLobbyRequest).isReady() == localPlayer.isReady();
		}
		return false;
	}

	private void updateLobbyButtons() {
		boolean inLobby = localPlayer != null && gameConnection == null;
		boolean canSend = inLobby && pendingLobbyRequest == null && selectedInstrument == null;
		readyButton.setEnabled(canSend && localPlayer.getInst() != null);
		readyButton.setText(localPlayer != null && localPlayer.isReady() ? "준비 취소" : "준비하기");
		startButton.setEnabled(canSend && canStartFromRoomState);
		instrumentSelectPanel.setSelectionEnabled(inLobby
				&& (pendingLobbyRequest == null || !MsgType.GAME_START_REQ.equals(pendingLobbyRequest.getType())));
	}

	private static String instrumentName(String inst) {
		if (inst == null) return "악기 미선택";
		switch (inst) {
			case "DRUM": return "드럼";
			case "BASS": return "베이스";
			case "GUITAR": return "기타";
			case "KEYBOARD": return "키보드";
			default: return inst;
		}
	}

//참가자 라벨 컴포넌트
	private static JPanel participantSlot(JLabel nameLabel, JLabel statusLabel) {
		JPanel slotPanel = new JPanel();
		slotPanel.setLayout(new BorderLayout(10, 0));
		slotPanel.add(nameLabel, BorderLayout.CENTER);
		slotPanel.add(statusLabel, BorderLayout.EAST);
		slotPanel.setBackground(Color.WHITE);
		return slotPanel;
	}

	private static JPanel headerPanel(String title, JComponent actionComponent) {
		JPanel headerPanel = new JPanel(new BorderLayout(12, 0));
		headerPanel.add(new JLabel(title), BorderLayout.EAST);
		headerPanel.add(actionComponent, BorderLayout.WEST);
		return headerPanel;
	}

	private static JPanel formFieldPanel(String name, JComponent inputComponent) {
		JPanel fieldPanel = new JPanel(new BorderLayout(0, 6));
		JLabel captionLabel = new JLabel(name);
		fieldPanel.add(captionLabel, BorderLayout.NORTH);
		fieldPanel.add(inputComponent, BorderLayout.CENTER);
		return fieldPanel;
	}

}
