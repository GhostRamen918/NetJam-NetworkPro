package server;

import java.io.IOException;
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

	// 해당 방 클래스 map 
	private Map<Integer, Room> rooms = new HashMap<>(); 

	// 방별 점수 기록 (서버가 켜져 있는 동안 끝난 판들, 총점 높은 순)
	private List<ScoreRecord> records = new ArrayList<>();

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

		// 제어 소켓 접속 받기 (외부 도움: 람다)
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

		// 인게임 소켓 접속 받기 (외부 도움: 람다)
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

	// 서버 종료 (외부 도움: synchronized)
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
	
	
	
	// ====== 방 관리 =======
	
	// 다음 만들 방 번호 
	private int nextRoomId = 1;

	// 여러 소켓 스레드가 동시에 방을 만들고 들어오므로 방 관리 메서드는 모두 synchronized (외부 도움: synchronized)
	public synchronized Room createRoom(String title) {
		Room newRoom = new Room(this, nextRoomId, title);
		rooms.put(nextRoomId, newRoom);
		log("방 생성: " + nextRoomId + " | " + title);
		nextRoomId++;
		return newRoom;
	}
	
	// 방 만들기 + 만든 사람 입장을 한 번에
	// (따로 하면 만든 사람이 들어가기 전에 다른 사람이 빈 방에 먼저 들어올 수 있음)
	public synchronized Room createAndJoinRoom(String title, ControlHandler h, String userId, String nickname) {
		Room r = createRoom(title);
		if (r.join(h, userId, nickname)) return r;
		rooms.remove(r.getRoomId()); // 입장 실패하면 빈 방 지우기
		log("방 삭제: " + r.getRoomId());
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
	public synchronized void leaveRoom(Room r, String userId, int roomId) {
		r.leave(userId);
		if (r.isEmpty()) {
			log("방 삭제: " + roomId);
			rooms.remove(roomId);
		} 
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

	// ===== 방별 점수 순위 (외부 도움(AI): 순위 기능) =====
	// 한 팀의 최고 기록: 총점 = 개인 점수 합 + 팀 점수
	private static class ScoreRecord {
		String teamKey; // 같은 팀 구분용: 참가자 ID를 정렬해서 이은 것 (예: "kim,seo")
		int roomId;
		String title;
		String players; // "ID(개인점수), ..."
		int personalSum;
		int teamScore;
		int total;

		ScoreRecord(String teamKey, int roomId, String title, String players, int personalSum, int teamScore) {
			this.teamKey = teamKey;
			this.roomId = roomId;
			this.title = title;
			this.players = players;
			this.personalSum = personalSum;
			this.teamScore = teamScore;
			this.total = personalSum + teamScore;
		}
	}

	// 끝난 판의 점수를 팀별 최고 기록으로 남기고 순위를 다시 매겨 화면에 표시 (외부 도움(AI): 순위 기능 / synchronized 블록, 람다)
	// 같은 팀(참가자 ID가 모두 같음)은 한 줄만: 새 총점이 더 높을 때만 바꾼다
	// Room의 synchronized 메서드 안에서 불리므로 서버(this) 대신 records로 잠근다 (서로 잠금을 기다리며 멈추는 것 방지)
	public void addRecord(String teamKey, int roomId, String title, String players, int personalSum, int teamScore) {
		List<Object[]> rows = new ArrayList<>();
		int total = personalSum + teamScore;
		String result; // 로그에 남길 결과
		synchronized (records) {
			// 같은 팀의 기존 기록 찾기
			ScoreRecord old = null;
			for (ScoreRecord r : records) {
				if (r.teamKey.equals(teamKey)) {
					old = r;
					break;
				}
			}

			ScoreRecord best; // 이 팀의 최고 기록 (순위 찾기용)
			if (old == null) { // 처음 기록하는 팀
				best = new ScoreRecord(teamKey, roomId, title, players, personalSum, teamScore);
				records.add(best);
				result = "새 기록";
			} else if (total > old.total) { // 최고 기록 갱신
				records.remove(old);
				best = new ScoreRecord(teamKey, roomId, title, players, personalSum, teamScore);
				records.add(best);
				result = "최고 기록 갱신 " + old.total + " → " + total;
			} else { // 기존 기록이 더 높거나 같음 → 그대로
				best = old;
				result = "갱신 안 됨 (최고 " + old.total + ")";
			}
			records.sort((a, b) -> b.total - a.total); // 총점 높은 순

			int rank = 0;
			int myRank = 0;
			for (int i = 0; i < records.size(); i++) {
				ScoreRecord r = records.get(i);
				if (i == 0 || r.total != records.get(i - 1).total) rank = i + 1; // 총점이 같으면 같은 등수
				if (r == best) myRank = rank;
				rows.add(new Object[] { rank + "위", "방 " + r.roomId + " " + r.title, r.players, r.personalSum, r.teamScore, r.total });
			}
			result += ", 팀 순위 " + myRank + "위";
		}
		log("점수 기록: [" + teamKey + "] 총점 " + total + " (개인 " + personalSum + " + 팀 " + teamScore + ") → " + result);
		if (frame != null) frame.showRanking(rows);
	}

	// ===== 화면 / 로그 =====
	// 서버 PC의 IP 찾기: 클라이언트가 입력할 주소를 화면에 보여주는 용도 (외부 도움: NetworkInterface, Collections.list)
	public static String getLocalIp() {
		try {
			// 이 PC의 네트워크 장치(와이파이, 유선 등)를 하나씩 보면서
			for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
				// 그 장치의 주소 중 192.168.x.x 같은 내부망 주소를 찾으면 바로 돌려준다
				for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
					if (addr.isSiteLocalAddress()) return addr.getHostAddress();
				}
			}
		} catch (SocketException e) {
			// 장치 정보를 못 읽으면 아래 기본값
		}
		return "127.0.0.1"; // 못 찾으면 이 PC 자신 (같은 PC에서만 접속 가능)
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
