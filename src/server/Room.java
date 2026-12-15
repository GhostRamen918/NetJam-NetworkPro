package server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Timer;
import java.util.TimerTask;

import protocol.ErrorMsg;
import protocol.GameLoadMsg;
import protocol.GameResultMsg;
import protocol.Msg;
import protocol.MsgType;
import protocol.PlaySyncMsg;
import protocol.PlayerInfo;
import protocol.RoomInfo;
import protocol.RoomStateMsg;
import protocol.SongEndMsg;

// 방 하나 (최대 4명)
// 여러 소켓 스레드가 같은 방을 동시에 바꾸므로 방 상태를 다루는 메서드는 synchronized (외부 도움: synchronized)
public class Room {

	private int roomId;
	private String title;
	private String hostId;
	// 방 상태 (서버 안에서만 씀, 오타 나면 컴파일 오류로 잡힘) (외부 도움: enum)
	private enum State { WAITING, LOADING, PLAYING }
	private State state = State.WAITING;

	// 시간 (ms)
	private static final long LOAD_TIMEOUT_MS = 10_000; // 전원 LOAD_DONE 기다리는 시간 (10초 넘으면 GAME_ABORT)
	private static final long PLAY_DELAY_MS = 3_000;    // PLAY_SYNC: 지금부터 몇 ms 뒤에 재생할지 (3초)
	private static final long SONG_END_WAIT_MS = 5_000; // 첫 SONG_END 뒤 나머지 사람을 기다리는 시간 (5초)

	private String songId = "0"; // 일단 하나의 노래로 진행
	private String difficulty = "EASY";
	private Map<String, Player> players = new LinkedHashMap<>(); // 유저 ID → 유저 (들어온 순서대로) (외부 도움: LinkedHashMap)
	private Timer loadTimer; // 로딩 10초 제한 (외부 도움: java.util.Timer)
	private Timer endTimer; // SONG_END 5초 대기 (외부 도움(AI): 종료 처리)
	
	private int teamCombo = 0;
	private int maxCombo = 0; // 한 판 동안 가장 높았던 팀 콤보
	private int teamScore = 0;

	private GameServer server;

	public Room(GameServer server, int roomId, String title) {
		this.server = server;
		this.roomId = roomId;
		this.title = title;
	}

	// ===== 대기실 =====

	// ROOM_JOIN: ID 중복, 정원(4명) 확인
	synchronized boolean join(ControlHandler h, String userId, String nickname) {
		// 준비 상태가 아닌 게임중이거나 로드중인 게임일 때 에러 
		if(state != State.WAITING) {
			h.send(new ErrorMsg(MsgType.ROOM_JOIN_FAIL, userId, MsgType.E_IN_GAME, "게임 중인 방이에요."));
			return false;
		}
		
		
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
	synchronized void leave(String userId) {
		Player p = players.remove(userId);
		if (p == null)
			return;
		if (p.game != null)
			p.game.close();
		server.log("퇴장: " + userId);

		if (players.isEmpty()) {
			hostId = null;
			teamCombo = 0;
			teamScore = 0;
			if (loadTimer != null) loadTimer.cancel();
			if (endTimer != null) endTimer.cancel(); // (외부 도움(AI): 종료 처리)
			state = State.WAITING;
		} else if (userId.equals(hostId)) {
			hostId = players.keySet().iterator().next(); // 다음 사람에게 방장 위임
			server.log("방장 위임: " + hostId);
		}
		
		if (state == State.LOADING && !players.isEmpty()) {
			abortGame("로딩 중에 " + userId + "님이 나가서 게임이 취소됐어요.");
		} else if (state == State.PLAYING && allSongEnded()) {
			finishGame(); // 나간 사람만 SONG_END를 안 보낸 상태였으면 바로 결과 (외부 도움(AI): 종료 처리)
		} else {
			sendRoomState();
		}
	}

	// SELECT_INST: 다른 사람이 고른 악기인지 확인
	synchronized void selectInst(String userId, String inst) {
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
	// 클라이언트는 악기를 고르기 전에는 준비 버튼을 비활성화하므로, 여기 걸리면 답 없이 무시한다
	synchronized void setReady(String userId, boolean ready) {
		Player p = players.get(userId);
		if (p == null)
			return;
		if (p.inst == null) {
			server.log("준비 무시(악기 없음): " + userId);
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
	
	// ===== 인게임 =====
	// CONN|유저ID: 대기실에 있는 ID인지 확인
	synchronized boolean connectGame(String userId, GameHandler g) {
		Player p = players.get(userId);
		if (p == null)
			return false;
		p.game = g;
		server.log("[인게임] 연결: " + userId);
		return true;
	}
	
	// 게임 시작 버튼 
	synchronized void startGame(String userId) {
		if(state != State.WAITING) {
			server.log("시작 무시: 이미 게임이 시작된 방입니다. " + roomId);
			return;
		}
		if(!hostId.equals(userId)) {
			server.log("시작 무시(방장 아님): " + userId + ", 방 " + roomId);
			return;
		}

		// 해당 플레이어들이 악기를 고르지 않았던가 준비를 안했을 경우
		for(Player p : players.values()) {
			if(p.inst == null || !p.ready) {
				server.log("시작 무시: 준비 안 된 사람 있음 " + p.userId);
				return;
			}
		}
		
		state = State.LOADING;
		// 누가 무슨 악기인지 저장
		Map<String, String> instByUser = new HashMap<>();
		for (Player p : players.values()) {
			// 해당 방에 있는 플레이어들의 로드가 되었는지의 값 초기화
			p.loaded = false;
			instByUser.put(p.userId, p.inst);
		}

		// 목록을 다 채운 다음에 보내기 (채우면서 보내면 앞 사람은 덜 찬 목록을 받음)
		for (Player p : players.values()) {
			p.control.send(new GameLoadMsg(songId, difficulty, instByUser));
		}
		server.log("게임 로드: 방 " + roomId + " " + instByUser);
		
		// 10초 안에 전원 LOAD_DONE이 안 오면 취소 (외부 도움: java.util.Timer, TimerTask)
		loadTimer = new Timer(true);
		loadTimer.schedule(new TimerTask() {
			@Override
			public void run() {
				loadTimeout(); // 10초 뒤에 실행됨
			}
		}, LOAD_TIMEOUT_MS);
		
	}
	// 로드 완료 받는 함수 
	synchronized void loadDone(String userId) {
		if (!players.containsKey(userId)) {
			server.log("로드 무시(방에 없음): " + userId + ", 방 " + roomId);
			return;
		} 
		if (state != State.LOADING) {
			server.log("로드 무시(로딩 중 아님): " + userId + ", 방 " + roomId);
			return;
		} 
		
		Player p = players.get(userId);
		if (p.game == null) { // 해당 플레이어의 인게임 소켓이 연결 안되었을때느 로드가 안됨.
			server.log("로드 무시(인게임 연결 안 됨): " + userId + ", 방 " + roomId);
			return;
		}
		p.loaded = true;
		
		for (Player other : players.values()) {
			if (!other.loaded) return;       
			// 아직 안 끝난 사람 있음 → 더 기다림
		}
		
		if (loadTimer != null) loadTimer.cancel();
		
		state = State.PLAYING;
		teamCombo = 0;
		maxCombo = 0; 
		teamScore = 0;
		// 개인 판정 개수 초기화 (외부 도움(AI): 종료 처리)
		for (Player player : players.values()) {
			player.perfect = 0;
			player.good = 0;
			player.miss = 0;
			player.score = 0;
			player.personalCombo = 0;
			player.personalScore = 0;
			player.songEnd = null;
		}
		// 서버 시각 기준 3초 뒤의 시각 (모두 같은 값을 받도록 반복문 밖에서 한 번만 계산)
		long targetTime = System.currentTimeMillis() + PLAY_DELAY_MS;
		for (Player player : players.values()) {
			player.control.send(new PlaySyncMsg(targetTime));
		}
		server.log("전원 로드 완료: 방 " + roomId + ", PLAY_SYNC targetTime=" + targetTime);
		
	}
	
	// 방 로드 중에 오류 나면 사용하는 코드 
	private void abortGame(String reason) {
		if (loadTimer != null) loadTimer.cancel();
		state = State.WAITING;
		
		for (Player p : players.values()) {
			p.ready = false;
			p.loaded = false;
		}
		for (Player p : players.values()) {
			p.control.send(new ErrorMsg(MsgType.GAME_ABORT, null, MsgType.E_LOAD_TIMEOUT, reason));
		}
		server.log("게임 취소: 방 " + roomId + " (" + reason + ")");

		sendRoomState();
	}
	
	// 인게임 소켓이 끊겼을 때: 그 사람의 game을 비운다
	// (같은 ID로 새로 연결한 소켓이 있으면 지우지 않도록 g가 같을 때만)
	synchronized void disconnectGame(String userId, GameHandler g) {
		Player p = players.get(userId);
		if (p != null && p.game == g) {
			p.game = null;
			server.log("[인게임] 연결 끊김: " + userId);
		}
	}

	// NOTE_JUDGE|유저ID|판정|개인점수 → 전체에 SYNC_STATUS
	synchronized void noteJudge(String userId, String judge, int score) {
		if (state != State.PLAYING) return;

		// 정해진 판정 6개가 아니면 무시
		switch (judge) {
		case "Perfect": case "Great": case "Good":
		case "Early": case "Late": case "Miss":
			break;
		default:
			server.log("[인게임] 판정 무시(모르는 값): " + userId + " " + judge);
			return;
		}

		// 0) 개인 판정 개수 세기 (Great·Good·Early·Late는 good) (외부 도움(AI): 종료 처리)
		Player me = players.get(userId);
		if (me != null) {
			if (judge.equals("Perfect")) me.perfect++;
			else if (judge.equals("Miss")) me.miss++;
			else me.good++;
			me.score += score;
			if (judge.equals("Perfect") || judge.equals("Great") || judge.equals("Good")) {
				me.personalCombo++;
			} else {
				me.personalCombo = 0;
			}
			me.personalScore += score * (1 + me.personalCombo / 10);
		}

		// 1) 팀 콤보 먼저 갱신
		if (judge.equals("Miss")) {
		    teamCombo = 0;
		    String line = MsgType.SYNC_STATUS + "|" + userId + "|" + judge;
		    for (Player p : players.values()) {
		        if (p.game != null) p.game.sendLine(line);
		    }
		    server.log("[인게임] s->c : " + line);
		} else {
		    teamCombo++;
		    if (teamCombo > maxCombo) maxCombo = teamCombo; // 최고 기록 갱신
		}

		// 2) 갱신된 콤보로 배율 계산: 0~9 1배, 10~19 2배, 20~29 3배, 30~ 4배
		int multiplier = 1 + teamCombo / 10;
		if (multiplier > 4)
			multiplier = 4;

		// 3) 팀 점수 = 개인점수 × 배율 (Miss는 0점)
		teamScore += score * multiplier;

		// 확인용: 판정마다 팀 콤보·배율·팀 점수가 어떻게 쌓이는지 찍기
		server.log("[인게임] " + userId + " " + judge + " +" + score + " (팀콤보 " + teamCombo + ", x" + multiplier + ", 팀점수 " + teamScore + ")");
	}

	// ===== 게임 종료 (외부 도움(AI): SONG_END·GAME_RESULT 처리 전체) =====

	// SONG_END: 전원 받으면 GAME_RESULT, 첫 SONG_END부터 5초 지나면 안 보낸 사람은 서버가 센 값으로 처리 (외부 도움(AI): 종료 처리 / java.util.Timer, TimerTask)
	synchronized void songEnd(String userId, SongEndMsg m) {
		if (state != State.PLAYING) {
			server.log("종료 무시(게임 중 아님): " + userId + ", 방 " + roomId);
			return;
		}
		Player p = players.get(userId);
		if (p == null || p.songEnd != null) return; // 방에 없거나 이미 받음
		p.songEnd = m;
		server.log("노래 끝: " + userId + " (P " + m.getPerfect() + ", G " + m.getGood() + ", M " + m.getMiss() + ", 점수 " + m.getScore() + ")");

		if (allSongEnded()) {
			finishGame();
			return;
		}
		if (endTimer == null) { // 첫 SONG_END일 때만 5초 타이머 시작
			endTimer = new Timer(true);
			endTimer.schedule(new TimerTask() {
				@Override
				public void run() {
					songEndTimeout(); // 5초 뒤에 실행됨
				}
			}, SONG_END_WAIT_MS);
		}
	}

	// 5초 대기가 끝났을 때 (타이머 스레드에서 불림) (외부 도움(AI): 종료 처리)
	synchronized void songEndTimeout() {
		if (state != State.PLAYING) return; // 그 사이 전원 받아서 이미 끝났으면 아무것도 안 함
		server.log("SONG_END 5초 초과: 방 " + roomId + ", 안 보낸 사람은 서버가 센 값으로 처리");
		finishGame();
	}

	// 전원 SONG_END를 보냈는지 확인 (외부 도움(AI): 종료 처리)
	private boolean allSongEnded() {
		if (players.isEmpty()) return false;
		for (Player p : players.values()) {
			if (p.songEnd == null) return false;
		}
		return true;
	}

	// 랭크 계산 후 전체에 GAME_RESULT, 대기실로 돌아가기 (외부 도움(AI): 종료 처리)
	private void finishGame() {
		if (endTimer != null) {
			endTimer.cancel();
			endTimer = null;
		}
		state = State.WAITING;

		List<SongEndMsg> results = new ArrayList<>();
		int scoreSum = 0; // 배율 없는 개인 점수 합 (랭크용)
		int noteCount = 0;
		for (Player p : players.values()) {
			SongEndMsg r = p.songEnd;
			if (r == null) { // 5초 안에 안 보냄 → NOTE_JUDGE로 센 값 사용
				r = new SongEndMsg(p.userId, p.perfect, p.good, p.miss, p.score);
			}
			results.add(new SongEndMsg(p.userId, r.getPerfect(), r.getGood(), r.getMiss(),
					r.getScore(), p.personalScore));
			scoreSum += r.getScore();
			noteCount += r.getPerfect() + r.getGood() + r.getMiss();
		}

		String rank = calculateRank(scoreSum, noteCount);
		boolean clear = !rank.equals("D");
		for (Player p : players.values()) {
			p.control.send(new GameResultMsg(clear, rank, teamScore, maxCombo, results));
		}
		server.log("게임 결과: 방 " + roomId + " 랭크 " + rank + ", 팀점수 " + teamScore + ", 최고콤보 " + maxCombo);

		// 방별 점수 순위에 기록 (총점 = 개인 점수 합 + 팀 점수) (외부 도움(AI): 순위 기능)
		String names = "";
		List<String> ids = new ArrayList<>();
		for (SongEndMsg r : results) {
			if (!names.isEmpty()) names += ", ";
			names += r.getUserId() + "(" + r.getScore() + ")";
			ids.add(r.getUserId());
		}
		Collections.sort(ids); // 들어온 순서가 달라도 같은 팀이면 같은 값이 되도록
		String teamKey = String.join(",", ids); // 예: "kim,seo"
		server.addRecord(teamKey, roomId, title, names, scoreSum, teamScore);

		// 대기실 복귀: 다시 준비부터
		for (Player p : players.values()) {
			p.ready = false;
			p.loaded = false;
			p.songEnd = null;
		}
		sendRoomState();
	}

	// 클라이언트 Grade와 같은 기준: 노트당 평균 40점 이상 S, 30 A, 24 B, 16 C, 나머지 D (외부 도움(AI): 종료 처리)
	private static String calculateRank(int scoreSum, int noteCount) {
		if (noteCount == 0) return "D";
		if (scoreSum >= noteCount * 40) return "S";
		if (scoreSum >= noteCount * 30) return "A";
		if (scoreSum >= noteCount * 24) return "B";
		if (scoreSum >= noteCount * 16) return "C";
		return "D";
	}

	// 헤당 방에 있는 플레이어들의 소켓 닫고 map 비우기
	void clearPlayers() {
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
	public synchronized boolean isWaiting() {
		return state == State.WAITING;
	}
	// 로딩 10초 제한이 지났을 때 (타이머 스레드에서 불림)
	synchronized void loadTimeout() {
		if (state != State.LOADING) return; // 그 사이 전원 완료됐거나 이미 취소됐으면 아무것도 안 함
		abortGame("로딩 시간이 초과돼서 게임이 취소됐어요.");
	}

}
