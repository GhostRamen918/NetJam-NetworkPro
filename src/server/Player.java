package server;

import protocol.SongEndMsg;

// 접속한 유저 한 명 (제어 소켓 + 인게임 소켓)
public class Player {
	String userId;
	String nickname;
	String inst; // 아직 안 골랐으면 null
	boolean ready;
	boolean loaded;  // 로드 완료 (새로)
	Room room;

	// 한 판 동안 NOTE_JUDGE로 서버가 직접 센 값 (SONG_END가 5초 안에 안 오면 이걸로 결과를 만든다)
	int perfect, good, miss, score;
	int personalCombo, personalScore;
	SongEndMsg songEnd; // 받은 SONG_END (아직 안 왔으면 null)

	ControlHandler control;
	GameHandler game; // 게임 시작 하기 전에는 null

	Player(String userId, String nickname, ControlHandler control) {
		this.userId = userId;
		this.nickname = nickname;
		this.control = control;
	}
}
