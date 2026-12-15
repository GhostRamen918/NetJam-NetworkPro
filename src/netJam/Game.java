// Game 클래스 : Game 클래스에서 만들어진 instance 변수를 이용해서 게임을 컨트롤. 
package netJam;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.swing.ImageIcon;

import netJam.NoteCharts.Direction;
import netJam.NoteCharts.Instrument;
import netJam.NoteCharts.Lane;
import protocol.GameResultMsg;
import protocol.SongEndMsg;

public class Game extends Thread {
	interface JudgementSender {
		void send(String judgement, int baseScore);
	}

	private static final int MISS_FLASH_MILLIS = 300;
	private static final int ROUTE_TOP = 30;
	private static final int GAME_INFO_Y = 660;
	private static final int KEY_PAD_HEIGHT = 40;
	private static final AffineTransform LEFT_PLAYFIELD = new AffineTransform();
	static {
		// 판정에 쓰는 좌표를 공유하고, 기타와 베이스 화면을 그릴 때만 회전(외부 참고)
		LEFT_PLAYFIELD.translate(Main.SCREEN_WIDTH + ROUTE_TOP, -300);
		LEFT_PLAYFIELD.rotate(Math.PI / 2);
		LEFT_PLAYFIELD.scale(1, 1.65);
	}
	private final JudgementSender judgementSender;
	private final Map<String, String> instrumentsByUser;
	private final Map<String, Long> missFlashUntil = new HashMap<>();
	// Thread : 하나의 프로그램 안에서 실행되는 작은 프로그램.
	// 즉, 전반적인 게임 틀 안에서 하나의 게임이 하나의 단위로써 동작 ==> Thread 이용 
	// 2. note 경로 구분선 이미지 
	private Image noteRouteLineImage = new ImageIcon(Main.class.getResource("images/noteRouteLine.png")).getImage();
	// 3. 게임정보 및 4. 판정선 이미지
	private Image judgementLineImage = new ImageIcon(Main.class.getResource("images/judgementLine.png")).getImage();
	private Image gameInfoImage = new ImageIcon(Main.class.getResource("images/gameInfo.png")).getImage();
	private final Image noteRouteImage = new ImageIcon(Main.class.getResource("images/noteRoute.png")).getImage();
	private final Image noteRoutePressedImage = new ImageIcon(Main.class.getResource("images/noteRoutePressed.png")).getImage();
	private final Image keyPadImage = new ImageIcon(Main.class.getResource("images/keyPadBasic.png")).getImage();
	private final Image keyPadPressedImage = new ImageIcon(Main.class.getResource("images/keyPadPressed.png")).getImage();
	private final Image resultBackgroundImage = new ImageIcon(Main.class.getResource("images/resultBackground.jpg")).getImage();
	private final Instrument instrument;
	private final boolean[] pressedLanes;
	// 8. 판정 이미지 - 판정 결과(Miss, Late, Good, Great, Perfect, Early) 및 판정결과 아래의 노란 불꽃 이미지 
	private Image yellowFlareImage;
	private Image judgeImage;
	// 7. 곡정보 - 1) 곡 제목 , 3) 난이도 
	private String titleName;
	private String difficulty;
	private final Beat[] beats;
	
	// 게임 음악 
	private Music gameMusic;
	
	// 점수
	private int totalScore=0;
	private int baseScoreTotal;
	private int perfectCount;
	private int goodCount;
	private int missCount;
	private GameResultMsg multiplayerResult;
	private List<SongEndMsg> rankedResults = List.of();
	private SongEndMsg localResult;
	private int combo=0;
	private int maxCombo=0;
	
	private final ArrayList<Note> noteList = new ArrayList<>();
	private volatile boolean allNotesSpawned;

	// 처리가 끝난 노트를 제거하고 판정선을 지나친 노트는 Miss로 반영한다.
	void update() {
		synchronized (noteList) {
			var notes = noteList.iterator();
			while (notes.hasNext()) {
				Note note = notes.next();
				if (!note.isProceeded()) {
					notes.remove();
					if (note.hasMissed()) applyJudgement("Miss");
				}
			}
		}
	}

	// 채보의 모든 노트를 생성했고 남은 노트도 없는지 확인한다.
	public boolean hasFinishedNotes() {
		// 다른 스레드가 같이 쓰고 있어서 안전하게 쓰기 위해
		synchronized (noteList) {
			return allNotesSpawned && noteList.isEmpty();
		}
	}

	// 플레이 모드에 맞춰 싱글 또는 멀티 결과 화면을 그린다.
	public void drawResult(Graphics2D g) {
		Grade grade = new Grade(baseScoreTotal, maxCombo, beats.length);
		//g.setColor(Color.BLACK);
		//g.fillRect(0, 0, Main.SCREEN_WIDTH, Main.SCREEN_HEIGHT);
		g.drawImage(resultBackgroundImage, 0, 0, Main.SCREEN_WIDTH, Main.SCREEN_WIDTH, null);
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		if (!instrumentsByUser.isEmpty()) {
			drawMultiplayerResult(g, grade);
			return;
		}
		g.setColor(Color.WHITE);
		g.setFont(new Font("Dialog", Font.BOLD, 52));
		drawCentered(g, "결과", 180);
		g.setFont(new Font("Dialog", Font.PLAIN, 26));
		drawCentered(g, titleName + " / " + difficulty, 228);
		drawCentered(g, "랭크", 290);
		g.setColor(Color.YELLOW);
		g.setFont(new Font("Dialog", Font.BOLD, 96));
		drawCentered(g, grade.rank, 388);
		g.setColor(Color.WHITE);
		g.setFont(new Font("Dialog", Font.BOLD, 36));
		drawCentered(g, "최종 점수  " + totalScore, 467);
		drawCentered(g, "최고 콤보  " + grade.maxCombo, 532);
	}

	// 개인 판정 횟수와 배율 적용 전 점수로 종료 메시지를 만든다.
	SongEndMsg createSongEnd(String userId) {
		return new SongEndMsg(userId, perfectCount, goodCount, missCount, baseScoreTotal);
	}

	// 서버 결과를 개인 점수순으로 정렬하고 내 결과를 따로 찾는다.
	void setMultiplayerResult(GameResultMsg result, String localUserId) {
		multiplayerResult = result;
		rankedResults = new ArrayList<>(result.getResults());
		rankedResults.sort(Comparator.comparingInt(SongEndMsg::getPersonalScore).reversed());
		localResult = rankedResults.stream()
				.filter(player -> localUserId.equals(player.getUserId()))
				.findFirst().orElse(null);
	}

	boolean hasMultiplayerResult() {
		return multiplayerResult != null;
	}

	private void drawMultiplayerResult(Graphics2D g, Grade grade) {
		Color secondaryText = new Color(192, 200, 216);
		//둥근 모서리 안꺠지게
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setColor(new Color(16, 21, 33, 238));
		g.fillRoundRect(112, 110, 1056, 500, 28, 28);
		g.setColor(Color.WHITE);
		g.setFont(new Font("Dialog", Font.BOLD, 38));
		g.drawString("멀티플레이 결과", 148, 170);
		g.setColor(secondaryText);
		g.setFont(new Font("Dialog", Font.PLAIN, 19));
		g.drawString(titleName + " / " + difficulty, 148, 202);

		g.setColor(new Color(33, 41, 58));
		g.fillRoundRect(148, 236, 306, 330, 20, 20);
		g.fillRoundRect(476, 236, 656, 330, 20, 20);
		g.setColor(secondaryText);
		g.setFont(new Font("Dialog", Font.PLAIN, 19));
		g.drawString("팀 점수", 176, 280);
		g.drawString("팀 랭크", 176, 368);
		g.setColor(Color.WHITE);
		g.setFont(new Font("Dialog", Font.BOLD, 34));
		if (multiplayerResult == null) {
			g.setFont(new Font("Dialog", Font.PLAIN, 18));
			g.drawString("서버 결과를 기다리는 중…", 176, 321);
			g.drawString("—", 176, 409);
		} else {
			g.drawString(Integer.toString(multiplayerResult.getTeamScore()), 176, 321);
			g.drawString(multiplayerResult.getRank(), 176, 409);
		}
		g.setColor(secondaryText);
		g.drawLine(176, 437, 426, 437);
		g.setFont(new Font("Dialog", Font.PLAIN, 18));
		int personalScore = localResult == null ? totalScore : localResult.getPersonalScore();
		g.drawString("내 점수  " + personalScore, 176, 474);
		g.drawString("내 랭크  " + grade.rank + "   ·   최고 콤보  " + grade.maxCombo, 176, 512);

		g.setColor(Color.WHITE);
		g.setFont(new Font("Dialog", Font.BOLD, 24));
		g.drawString("팀 내 순위표", 502, 280);
		g.setColor(secondaryText);
		g.setFont(new Font("Dialog", Font.PLAIN, 17));
		g.drawString("순위", 512, 320);
		g.drawString("플레이어", 610, 320);
		g.drawString("악기", 870, 320);
		g.drawString("개인 점수", 1015, 320);

		int rowY = 335;
		int rank = 1;
		for (int i = 0; i < rankedResults.size(); i++) {
			SongEndMsg participant = rankedResults.get(i);
			if (i > 0 && participant.getPersonalScore() < rankedResults.get(i - 1).getPersonalScore()) rank = i + 1;
			String userId = participant.getUserId();
			g.setColor(new Color(46, 55, 74));
			g.fillRoundRect(502, rowY, 604, 42, 12, 12);
			g.setColor(Color.WHITE);
			g.drawString(Integer.toString(rank), 520, rowY + 27);
			g.drawString(instrumentsByUser.getOrDefault(userId, "—"), 870, rowY + 27);
			g.drawString(Integer.toString(participant.getPersonalScore()), 1040, rowY + 27);

			Graphics2D nameGraphics = (Graphics2D) g.create();
			nameGraphics.clipRect(610, rowY, 240, 42);
			nameGraphics.drawString(userId, 610, rowY + 27);
			nameGraphics.dispose();
			rowY += 50;
		}
	}

	private void drawCentered(Graphics2D g, String text, int y) {
		int x = (Main.SCREEN_WIDTH - g.getFontMetrics().stringWidth(text)) / 2;
		g.drawString(text, x, y);
	}

	public Game(String titleName, String difficulty, String musicTitle, Instrument instrument) {
		this(titleName, difficulty, musicTitle, instrument, Map.of(), null);
	}

	Game(String titleName, String difficulty, String musicTitle, Instrument instrument,
			Map<String, String> instrumentsByUser, JudgementSender judgementSender) {
		this.titleName = titleName;
		this.difficulty = difficulty;
		this.beats = NoteCharts.getBeats(musicTitle, difficulty, instrument);
		this.instrument = instrument;
		this.instrumentsByUser = new TreeMap<>(instrumentsByUser);
		this.judgementSender = judgementSender;
		this.pressedLanes = new boolean[instrument.lanes.size()];
		gameMusic = new Music(musicTitle, false);
	}

	boolean isMusicLoaded() {
		return gameMusic.isLoaded();
	}
	
	// 게임 화면에서 그려줘야 하는 요소들 
	public void screenDraw(Graphics2D g) {
		boolean movesLeft = instrument.direction == Direction.LEFT;
		Graphics2D playfieldGraphics = (Graphics2D) g.create();
		if (movesLeft) {
			//방향 변경(외부 참고)
			playfieldGraphics.transform(LEFT_PLAYFIELD);
			playfieldGraphics.clipRect(0, ROUTE_TOP, Main.SCREEN_WIDTH, GAME_INFO_Y - ROUTE_TOP);
		}
		drawLanes(playfieldGraphics);
		g.drawImage(gameInfoImage, 0, GAME_INFO_Y, null);
		if (movesLeft) {
			Lane first = instrument.lanes.get(0);
			Lane last = instrument.lanes.get(instrument.lanes.size() - 1);
			int laneEnd = last.x + last.widthInTiles * Lane.TILE_WIDTH;
			playfieldGraphics.drawImage(judgementLineImage, first.x, instrument.judgementY,
					laneEnd - first.x, KEY_PAD_HEIGHT, null);
		} else {
			playfieldGraphics.drawImage(judgementLineImage, 0, instrument.judgementY, null);
		}
		synchronized (noteList) {
			for (Note note : noteList) {
				if (note.isProceeded()) note.screenDraw(playfieldGraphics);
			}
		}
		g.setColor(Color.white);
		// Antialiasing - 글자 안 깨지게.
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		// 7. 곡정보 - 1) 곡 제목 
		g.setColor(Color.WHITE);
		g.setFont(new Font("Arial", Font.BOLD, 30));
		g.drawString(titleName, 20, 702);
		// 7. 곡정보 - 2) 점수 
		g.setColor(Color.LIGHT_GRAY);
		g.setFont(new Font("Arial", Font.BOLD, 30));
		g.drawString(Integer.toString(totalScore), 600, 702);
		// 7. 곡정보 - 3) 난이도 
		g.drawString(difficulty, 1190, 702);
		// 7. 곡정보 - 4) 콤보
		g.setColor(Color.YELLOW);
		g.setFont(new Font("Arial", Font.BOLD, 30));
		if (movesLeft) {
			String comboText = Integer.toString(combo);
			g.drawString(comboText, 108 - g.getFontMetrics().stringWidth(comboText) / 2, 378);
			g.drawImage(yellowFlareImage, 0, 390, 216, 121, null);
			g.drawImage(judgeImage, 0, 430, 216, 48, null);
		} else {
			g.drawString(Integer.toString(combo), 1140, 350);
			g.drawImage(yellowFlareImage, 335, 330, null);
			g.drawImage(judgeImage, 460, 420, null);
		}
		drawKeyPads(playfieldGraphics, g, movesLeft);
		playfieldGraphics.dispose();
		drawParticipants(g);
	}

	void flashMiss(String userId) {
		if (instrumentsByUser.containsKey(userId)) {
			missFlashUntil.put(userId, System.currentTimeMillis() + MISS_FLASH_MILLIS);
		}
	}

	private void drawParticipants(Graphics2D g) {
		if (instrumentsByUser.isEmpty()) return;

		Graphics2D participantGraphics = (Graphics2D) g.create();
		participantGraphics.clipRect(24, 80, 144, 236);
		participantGraphics.setFont(new Font("Dialog", Font.BOLD, 14));
		long now = System.currentTimeMillis();
		int y = 80;
		for (Map.Entry<String, String> participant : instrumentsByUser.entrySet()) {
			String userId = participant.getKey();
			boolean flashing = missFlashUntil.getOrDefault(userId, 0L) > now;
			participantGraphics.setColor(flashing ? new Color(179, 37, 48) : new Color(39, 43, 55));
			participantGraphics.fillRoundRect(24, y, 144, 50, 12, 12);
			participantGraphics.setColor(Color.WHITE);
			participantGraphics.drawString(participant.getValue(), 34, y + 20);
			participantGraphics.drawString(userId, 34, y + 39);
			y += 60;
		}
		participantGraphics.dispose();
	}

	private void drawLanes(Graphics2D g) {
		for (int i = 0; i < instrument.lanes.size(); i++) {
			Lane lane = instrument.lanes.get(i);
			Image route = pressedLanes[i] ? noteRoutePressedImage : noteRouteImage;
			for (int tile = 0; tile < lane.widthInTiles; tile++) {
				g.drawImage(route, lane.x + tile * Lane.TILE_WIDTH, ROUTE_TOP, null);
			}
			g.drawImage(noteRouteLineImage, lane.x - 4, ROUTE_TOP, null);
		}
		Lane last = instrument.lanes.get(instrument.lanes.size() - 1);
		g.drawImage(noteRouteLineImage, last.x + last.widthInTiles * Lane.TILE_WIDTH, ROUTE_TOP, null);
	}

	private void drawKeyPads(Graphics2D playfieldGraphics, Graphics2D labelGraphics, boolean movesLeft) {
		labelGraphics.setFont(new Font("Arial", Font.PLAIN, 26));
		labelGraphics.setColor(Color.DARK_GRAY);
		for (int i = 0; i < instrument.lanes.size(); i++) {
			Lane lane = instrument.lanes.get(i);
			String label = lane.noteName.equals("Space") ? "Space Bar" : lane.noteName;
			int centerX = lane.x + lane.widthInTiles * Lane.TILE_WIDTH / 2;
			int labelY = instrument.judgementY + 29;
			if (movesLeft) {
				Point2D center = LEFT_PLAYFIELD.transform(
						new Point2D.Double(centerX, instrument.judgementY + KEY_PAD_HEIGHT / 2), null);
				centerX = (int) center.getX();
				labelY = (int) center.getY() + labelGraphics.getFontMetrics().getAscent() / 3;
			}
			labelGraphics.drawString(label, centerX - labelGraphics.getFontMetrics().stringWidth(label) / 2, labelY);
			Image pad = pressedLanes[i] ? keyPadPressedImage : keyPadImage;
			for (int tile = 0; tile < lane.widthInTiles; tile++) {
				playfieldGraphics.drawImage(pad, lane.x + tile * Lane.TILE_WIDTH, instrument.judgementY, null);
			}
		}
	}

	// 누른 키에 해당하는 노트를 판정하고 악기 효과음이 있으면 재생한다.
	public void keyPressed(int keyCode) {
		for (int i = 0; i < instrument.lanes.size(); i++) {
			Lane lane = instrument.lanes.get(i);
			if (lane.keyCode == keyCode) {
				pressedLanes[i] = true;
				judge(lane.noteName);
				if (lane.soundFile != null) {
					new Music(lane.soundFile, false).start();
				}
				return;
			}
		}
	}

	public void keyReleased(int keyCode) {
		for (int i = 0; i < instrument.lanes.size(); i++) {
			if (instrument.lanes.get(i).keyCode == keyCode) {
				pressedLanes[i] = false;
				return;
			}
		}
	}
	// <run 함수> Game 클래스에서 만든 instance 변수는 run 메소드 안에 있는 내용을 실행한다. 
	@Override
	public void run() {
		dropNotes();
	}
	
	// <Game 쓰레드 종료 함수> 
	public void close() { 
		gameMusic.close();
		this.interrupt();
		synchronized (noteList) {
			for (Note note : noteList) note.close();
			noteList.clear();
		}
	}
	
	// <note 떨어뜨리는 함수>
	private void dropNotes() {
		// note 생성
		int i=0;
		gameMusic.start();
		while(i < beats.length && !isInterrupted()) {
			boolean dropped = false;
			if(beats[i].getTime() <= gameMusic.getTime()) { // 비트가 떨어지는 시간대가 gameMusic의 시간보다 작다면 (곡이 진행되고 있다면)  
				Note note = new Note(beats[i].getNoteName(), instrument);  // 노트 만든다
				synchronized (noteList) {
					if (isInterrupted()) return;
					noteList.add(note);
					note.start();
				}
				i++;
			}
			if(!dropped) {
				try {
					Thread.sleep(5); //5ms 쉬도록. 
				}catch (InterruptedException e) {
					return;
				}
			}
		}
		allNotesSpawned = i == beats.length;
		// note가 떨어지지 않은 경우에는 무한정 반복하는 것이 아니라, 텀을 두면서 note를 떨어뜨림
		// ==> 더 효율적. 자원의 낭비를 줄일 수 있음. 애니메이션이 더 매끄럽게 나온다. 
	}
	
	//<판정 함수> - 유저가 입력한 키가 실제 note의 키와 동일하면 Note.java의 judge함수에서 값을 받아서 judgeEvent 함수에 넘긴다. 
	public void judge(String input) {
		update();
		synchronized (noteList) {
			for (Note note : noteList) {
				if (note.isProceeded() && input.equals(note.getNoteType())) {
					applyJudgement(note.judge());
					break;
				}
			}
		}
	}

	// 판정을 점수와 콤보에 반영하고 멀티플레이에서는 기본 점수를 서버에 전송한다.
	private void applyJudgement(String result) {
		if ("None".equals(result)) return;

		judgeEvent(result);
		comboEvent(result);
		int baseScore = Grade.pointsFor(result);
		baseScoreTotal += baseScore;
		int multiplier = judgementSender == null ? 1 : 1 + combo / 10;
		totalScore += baseScore * multiplier;
		if (judgementSender != null) {
			switch (result) {
				case "Perfect": perfectCount++; break;
				case "Miss": missCount++; break;
				default: goodCount++;
			}
			judgementSender.send(result, baseScore);
		}
	}
	
	//<판정 이벤트 함수> - Note.java의 judge결과에 따라 이미지를 노출한다. 
	public void judgeEvent(String judge) {
		if(!judge.equals("None")) { // 판정 결과가 none이 아니라면 노란불꽃 이미지 넣어준다 
			yellowFlareImage = new ImageIcon(Main.class.getResource("images/yellowFlare.png")).getImage();
		}
		if(judge.equals("Miss")) {
			judgeImage = new ImageIcon(Main.class.getResource("images/judgeMiss.png")).getImage();
		}
		else if(judge.equals("Late")) {
			judgeImage = new ImageIcon(Main.class.getResource("images/judgeLate.png")).getImage();
		}
		else if(judge.equals("Good")) {
			judgeImage = new ImageIcon(Main.class.getResource("images/judgeGood.png")).getImage();
		}
		else if(judge.equals("Great")) {
			judgeImage = new ImageIcon(Main.class.getResource("images/judgeGreat.png")).getImage();
		}
		else if(judge.equals("Perfect")) {
			judgeImage = new ImageIcon(Main.class.getResource("images/judgePerfect.png")).getImage();
		}
		else if(judge.equals("Early")) {
			judgeImage = new ImageIcon(Main.class.getResource("images/judgeEarly.png")).getImage();
		}		
	}
	
//	//<채점 함수> - 유저가 입력한 키가 실제 note의 키와 동일하면 Note.java의 score함수에서 값을 받아서 scoreEvent 함수에 넘긴다. 
//	public void score(String input) {
//		for(int i=0; i<noteList.size(); i++) {
//			Note note = noteList.get(i);
//			if(input.equals(note.getNoteType())) {
//				scoreEvent(note.score());
//				break;
//			}
//		}
//	}
	
//	//<채점 이벤트 함수> - Note.java의 judge결과에 따라 이미지를 노출한다.
//	public void scoreEvent(int score) {
//		if(score==10) {
//			totalScore+=10;
//			//System.out.println("Total score="+totalScore);
//		}
//		else if(score==20) {
//			totalScore+=20;
//			//System.out.println("Total score="+totalScore);
//		}
//		else if(score==30) {
//			totalScore+=30;
//			//System.out.println("Total score="+totalScore);
//		}
//		else if(score==40) {
//			totalScore+=40;
//			//System.out.println("Total score="+totalScore);
//		}
//	}
	
	//<콤보 이벤트 함수> - Note.java의 judge결과에 따라 콤보 수를 계산한다.
	public void comboEvent(String judge) {
		if(judge.equals("Good") || judge.equals("Great") || judge.equals("Perfect"))
			combo++;
		else
			combo = 0;
		
		if(maxCombo < combo)
			maxCombo = combo;
	}
}
