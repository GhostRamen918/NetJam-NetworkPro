package server;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import protocol.ErrorMsg;
import protocol.Msg;
import protocol.MsgType;
import protocol.PlayerInfo;
import protocol.RoomInfo;
import protocol.RoomStateMsg;

// 방 하나 (최대 4명)
public class Room {

	private int roomId;
	private String title;
	private String hostId;
	private String songId = "0"; // 일단 하나의 노래로 진행
	private String difficulty = "EASY";
	private Map<String, Player> players = new LinkedHashMap<>(); // 유저 ID → 유저 (들어온 순서대로)

	private int combo = 0;
	private int teamScore = 0;

	private GameServer server;

	public Room(GameServer server, int roomId, String title) {
		this.server = server;
		this.roomId = roomId;
		this.title = title;
	}

	// ===== 대기실 =====

	// ROOM_JOIN: ID 중복, 정원(4명) 확인
	public synchronized boolean join(ControlHandler h, String userId, String nickname) {
		if (userId == null || userId.isBlank() || nickname == null || nickname.isBlank()) {
			h.send(new ErrorMsg(MsgType.ROOM_JOIN_FAIL, userId, MsgType.E_INVALID_NAME, "ID와 닉네임을 입력해 주세요."));
			return false;
		}
		if (players.containsKey(userId)) {
			h.send(new ErrorMsg(MsgType.ROOM_JOIN_FAIL, userId, MsgType.E_DUPLICATE_ID, "이미 있는 ID"));
			server.log("입장 거부(중복 ID): " + userId);
			return false;
		}
		if (players.size() >= GameServer.MAX_PLAYERS) {
			h.send(new ErrorMsg(MsgType.ROOM_JOIN_FAIL, userId, MsgType.E_FULL, "방이 꽉 참"));
			server.log("입장 거부(정원 초과): " + userId);
			return false;
		}

		players.put(userId, new Player(userId, nickname, h));
		if (hostId == null)
			hostId = userId; // 처음 들어온 사람이 방장
		server.log("입장: " + userId + " (" + nickname + ")");

		h.send(new Msg(MsgType.ROOM_JOIN_OK, userId));
		sendRoomState();
		return true;
	}

	// ROOM_EXIT 또는 연결 끊김
	public synchronized void leave(String userId) {
		Player p = players.remove(userId);
		if (p == null)
			return;
		if (p.game != null)
			p.game.close();
		server.log("퇴장: " + userId);

		if (players.isEmpty()) {
			hostId = null;
			combo = 0;
			teamScore = 0;
		} else if (userId.equals(hostId)) {
			hostId = players.keySet().iterator().next(); // 다음 사람에게 방장 위임
			server.log("방장 위임: " + hostId);
		}
		sendRoomState();
	}

	// SELECT_INST: 다른 사람이 고른 악기인지 확인
	public synchronized void selectInst(String userId, String inst) {
		Player p = players.get(userId);
		if (p == null)
			return;
		for (Player other : players.values()) {
			if (other != p && inst.equals(other.inst)) {
				p.control.send(new ErrorMsg(MsgType.SELECT_INST_FAIL, userId, MsgType.E_INST_TAKEN, "이미 선택된 악기"));
				return;
			}
		}
		p.inst = inst;
		server.log("악기 선택: " + userId + " → " + inst);
		sendRoomState();
	}

	// READY_TOGGLE: 악기를 골랐는지 확인
	public synchronized void setReady(String userId, boolean ready) {
		Player p = players.get(userId);
		if (p == null)
			return;
		if (p.inst == null) {
			p.control.send(new ErrorMsg(MsgType.READY_FAIL, userId, MsgType.E_NO_INST, "악기를 먼저 선택"));
			return;
		}
		p.ready = ready;
		server.log("준비: " + userId + " → " + ready);
		sendRoomState();
	}

	// 전체에게 ROOM_STATE
	private void sendRoomState() {
		for (Player p : players.values()) {
			p.control.send(makeRoomState()); // 같은 객체를 다시 보내면 예전 값이 가서 매번 새로 만든다
		}
		server.updateFrame();
	}

	private RoomStateMsg makeRoomState() {
		List<PlayerInfo> list = new ArrayList<>();
		for (Player p : players.values()) {
			list.add(new PlayerInfo(p.userId, p.nickname, p.inst, p.ready));
		}
		return new RoomStateMsg(roomId, title, hostId, songId, difficulty, list); // 방이 1개라 번호는 1로 고정
	}

	////// 인게임

	// CONN|유저ID: 대기실에 있는 ID인지 확인
	synchronized boolean connectGame(String userId, GameHandler g) {
		Player p = players.get(userId);
		if (p == null)
			return false;
		p.game = g;
		server.log("[인게임] 연결: " + userId);
		return true;
	}

	// NOTE_JUDGE|유저ID|악기|판정|점수 → 전체에 SYNC_STATUS
	public synchronized void noteJudge(String userId, String inst, String judge, int score) {
		if (judge.equals("MISS"))
			combo = 0;
		else
			combo++;
		int multiplier = 1 + combo / 10; // TODO 배율 규칙 정해지면 수정 (지금은 콤보 10마다 +1)
		if (multiplier > 4)
			multiplier = 4;
		teamScore += score * multiplier;

		String line = "SYNC_STATUS|" + userId + "|" + inst + "|" + judge + "|" + combo + "|" + multiplier + "|"
				+ teamScore;
		for (Player p : players.values()) {
			if (p.game != null)
				p.game.sendLine(line);
		}
		server.log("[인게임] " + line);
	}

	// 헤당 방에 있는 플레이어들의 소켓 닫고 map 비우기
	public void clearPlayers() {
		for (Player p : players.values()) {
			p.control.close();
			if (p.game != null)
				p.game.close();
		}
		players.clear();
		hostId = null;
	}

	public synchronized boolean isEmpty() {
		return players.isEmpty();
	}

	public synchronized int size() {
		return players.size();
	}
	
	public int getRoomId() { return roomId; }
	
	// 방 목록에 들어갈 요약 정보
	public synchronized RoomInfo toRoomInfo() {
		String hostNick = (hostId == null) ? "-" : players.get(hostId).nickname;
		return new RoomInfo(roomId, title, hostNick, players.size(), GameServer.MAX_PLAYERS);
	}

	// 서버 화면 표에 넣을 줄 만들기 (방장, ID, 닉네임, 악기, 준비)
	public synchronized void addRows(List<Object[]> rows) {
		for (Player p : players.values()) {
			rows.add(new Object[] { p.userId.equals(hostId) ? "★" : "", p.userId, p.nickname,
					p.inst == null ? "-" : p.inst, p.ready ? "O" : "" });
		}
	}
	public synchronized boolean hasPlayer(String userId) {
		return players.containsKey(userId);
	}

}
