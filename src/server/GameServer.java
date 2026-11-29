package server;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import protocol.ErrorMsg;
import protocol.Msg;
import protocol.MsgType;
import protocol.PlayerInfo;
import protocol.RoomCreateMsg;
import protocol.RoomInfo;
import protocol.RoomJoinMsg;
import protocol.RoomStateMsg;

// 게임 서버 (방 1개, 최대 4명)
// 제어 소켓(6000), 인게임 소켓(6001) 두 개를 열고 접속한 클라이언트마다 스레드를 만든다.
public class GameServer {

	public static final int CONTROL_PORT = 6000;
	public static final int GAME_PORT = 6001;
	private static final int ROOM_ID = 1;
	private static final String DEFAULT_ROOM_TITLE = "NetJam";

	private ServerFrame frame; 
	private ServerSocket controlServer; // 6000
	private ServerSocket gameServer; // 6001
	private boolean running = false;

	private Map<Integer, Room> rooms = new HashMap<>(); 
	private String hostId; 
	private String roomTitle = DEFAULT_ROOM_TITLE;
	private String songId = "0";
	private String difficulty = "EASY";

	private int combo = 0;
	private int teamScore = 0;

	public GameServer(ServerFrame frame) {
		this.frame = frame;
	}

	// 서버 시작
	public void start() {
		try {
			controlServer = new ServerSocket(CONTROL_PORT);
			gameServer = new ServerSocket(GAME_PORT);
		} catch (IOException e) {
			//e.printStackTrace();
			System.out.println("controlServer, gameServer 소켓 생성 에러 > " + e.getMessage());
		}
		
		running = true;
		log("서버 시작 (제어 " + CONTROL_PORT + ", 인게임 " + GAME_PORT + ")");

		// 제어 소켓 접속 받기
		new Thread(() -> {
			while (running) {
				try {
					Socket socket = controlServer.accept();
					log("[제어] 접속: " + socket.getInetAddress());
					new Thread(new ControlHandler(this, socket)).start();
				} catch (IOException e) {
					if (running) log("[제어] 접속 오류: " + e.getMessage());
				}
			}
		}).start();

		// 인게임 소켓 접속 받기
		new Thread(() -> {
			while (running) {
				try {
					Socket socket = gameServer.accept();
					new Thread(new GameHandler(this, socket)).start();
				} catch (IOException e) {
					if (running) log("[인게임] 접속 오류: " + e.getMessage());
				}
			}
		}).start();
	}

	// 서버 종료
	public synchronized void stop() {
		running = false;
		try {
			controlServer.close();
			gameServer.close();
		} catch (IOException e) {
			System.out.println("서버 소켓 닫기 오류 > " + e.getMessage());
		}
		
		for(Room r : rooms.values()) {
			r.clearPlayers();
		}
		rooms.clear();
		log("서버 중지");
		updateFrame();
	}
	
	private int nextRoomId = 1;
	
	// ====== 방 관리 =======
	public synchronized Room createRoom() {
		Room newRoom = new Room(this, nextRoomId);
		rooms.put(nextRoomId, newRoom);
		log("방 생성: " + nextRoomId);
		nextRoomId++;
		return newRoom;
	}
	
	public synchronized Room findRoom(int roomId) {
		return rooms.get(roomId);
	}
	
	public synchronized void removeRoom(int roomId) {
		log("방 삭제: " + roomId);
		rooms.remove(roomId);
	}
	
	public synchronized Room findRoomByUser(String userId) {
		for (Room r : rooms.values()) {
			if (r.hasPlayer(userId)) {
				return r;
			}
		}
		return null; 
	}

	// ===== 화면 / 로그 =====
	public void log(String text) {
		if (frame != null) frame.addLog(text);
		else System.out.println(text);
	}

	// 서버 화면의 표 갱신 (방장, ID, 닉네임, 악기, 준비)
	public void updateFrame() {
		if (frame == null) return;
		List<Object[]> rows = new ArrayList<>();
		for (Room r : rooms.values()) {
			r.addRows(rows); // 각 방이 자기 사람들 줄을 채워줌
		}
		frame.showPlayers(rows);
	}

}
