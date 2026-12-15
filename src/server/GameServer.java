package server;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import protocol.ErrorMsg;
import protocol.MsgType;
import protocol.RoomInfo;
import protocol.RoomListMsg;

// 게임 서버 (방 1개, 최대 4명)
// 제어 소켓(6000), 인게임 소켓(6001) 두 개를 열고 접속한 클라이언트마다 스레드를 만든다.
public class GameServer {

	public static final int CONTROL_PORT = 6000;
	public static final int GAME_PORT = 6001;
	public static final int MAX_PLAYERS = 4;

	private ServerFrame frame; 
	private ServerSocket controlServer; // 6000
	private ServerSocket gameServer; // 6001
	private boolean running = false;

	private Map<Integer, Room> rooms = new HashMap<>(); 

	public GameServer(ServerFrame frame) {
		this.frame = frame;
	}

	// 서버 시작
	// 포트가 이미 쓰이고 있으면 IOException을 던져서 서버 화면이 실패 알림을 띄우게 한다
	public void start() throws IOException {
		controlServer = new ServerSocket(CONTROL_PORT);
		gameServer = new ServerSocket(GAME_PORT);

		running = true;
		log("서버 시작 (제어 " + CONTROL_PORT + ", 인게임 " + GAME_PORT + ")");
		log("서버 IP: " + getLocalIp() + " (클라이언트 서버 주소 칸·server.txt에 이 값을 넣기)");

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
	public synchronized Room createRoom(String title) {
		Room newRoom = new Room(this, nextRoomId, title);
		rooms.put(nextRoomId, newRoom);
		log("방 생성: " + nextRoomId);
		nextRoomId++;
		return newRoom;
	}
	
	public synchronized Room findRoom(int roomId) {
		return rooms.get(roomId);
	}

	// 방 만들기 + 만든 사람 입장을 한 번에
	// (따로 하면 만든 사람이 들어가기 전에 다른 사람이 빈 방에 먼저 들어올 수 있음)
	public synchronized Room createAndJoinRoom(String title, ControlHandler h, String userId, String nickname) {
		Room r = createRoom(title);
		if (r.join(h, userId, nickname)) return r;
		removeRoom(r.getRoomId()); // 입장 실패하면 빈 방 지우기
		return null;
	}

	// 방 입장: 방 찾기 + 들어가기를 한 번에 (그 사이에 방이 지워지지 않게)
	// 실패 이유(없는 방, 중복 ID, 정원 초과, 게임 중)는 여기나 Room.join()에서 보낸다
	public synchronized Room joinRoom(int roomId, ControlHandler h, String userId, String nickname) {
		Room r = rooms.get(roomId);
		if (r == null) {
			h.send(new ErrorMsg(MsgType.ROOM_JOIN_FAIL, userId, MsgType.E_NO_SUCH_ROOM, "방을 찾을 수 없어요. 방 목록을 새로고침해 주세요."));
			return null;
		}
		return r.join(h, userId, nickname) ? r : null;
	}

	// 방 나가기: 나가기 + 비었으면 삭제를 한 번에 (그 사이에 누가 들어와도 방이 지워지지 않게)
	public synchronized void leaveRoom(Room r, String userId) {
		r.leave(userId);
		if (r.isEmpty()) removeRoom(r.getRoomId());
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
	// 방 목록 요청(ROOM_LIST_REQ)에 대한 응답: 
	// 지금 들어갈 수 있는(대기 중인) 방만 담는다
	public synchronized RoomListMsg getJoinableRoomList() {
		List<RoomInfo> list = new ArrayList<>();
		for (Room r : rooms.values()) {
			if (r.isWaiting()) list.add(r.toRoomInfo());
		}
		return new RoomListMsg(list);
	}

	// ===== 화면 / 로그 =====
	// 이 PC의 IP (같은 와이파이·실습실 안에서 접속할 때 쓰는 주소)
	// 켜져 있는 네트워크 중 루프백(127.0.0.1)이 아닌 IPv4를 찾고, 192.168·10.·172.16~31 같은 내부 주소를 먼저 고른다
	public static String getLocalIp() {
		String fallback = null;
		try {
			for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
				if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
				for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
					if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) continue;
					if (addr.isSiteLocalAddress()) return addr.getHostAddress();
					if (fallback == null) fallback = addr.getHostAddress();
				}
			}
		} catch (SocketException e) {
			// 네트워크 정보를 못 읽으면 아래 기본값
		}
		return fallback != null ? fallback : "127.0.0.1";
	}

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
