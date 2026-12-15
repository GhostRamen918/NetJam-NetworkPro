package protocol;

import java.util.List;

/** GAME_RESULT: 팀 결과 + 유저별 결과 (서버 → 그 방 사람 전체). 받으면 결과 화면 표시 후 대기실 복귀 */
public class GameResultMsg extends Msg {
	private boolean clear;
	private String rank; // S, A, B, C, D
	private int teamScore; // 배율까지 들어간 팀 점수
	private int maxCombo; // 한 판 동안 가장 높았던 팀 콤보
	private List<SongEndMsg> results; // 유저별 결과 (ArrayList 등 직렬화되는 List로 넣기)

	public GameResultMsg(boolean clear, String rank, int teamScore, int maxCombo, List<SongEndMsg> results) {
		super(MsgType.GAME_RESULT, null);
		this.clear = clear;
		this.rank = rank;
		this.teamScore = teamScore;
		this.maxCombo = maxCombo;
		this.results = results;
	}

	public boolean isClear() {
		return clear;
	}

	public String getRank() {
		return rank;
	}

	public int getTeamScore() {
		return teamScore;
	}

	public int getMaxCombo() {
		return maxCombo;
	}

	public List<SongEndMsg> getResults() {
		return results;
	}
}
