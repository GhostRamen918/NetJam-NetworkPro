package server;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;

import protocol.MsgType;

// 인게임 소켓 - 클라이언트 한 명당 하나 (문자열 한 줄씩, UTF-8)
public class GameHandler implements Runnable {

	// 형식 오류 응답: ERR|BAD_FORMAT
	private static final String BAD_FORMAT = MsgType.ERR + "|" + MsgType.E_BAD_FORMAT;

	private GameServer server;
	private Socket socket;
	private BufferedReader in;
	private BufferedWriter out;
	private Room room;
	private String userId;

	public GameHandler(GameServer server, Socket socket) {
		this.server = server;
		this.socket = socket;
	}

	@Override
	public void run() {
		try {
			socket.setTcpNoDelay(true);
			in = new BufferedReader(new InputStreamReader(socket.getInputStream(), "UTF-8"));
			out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), "UTF-8"));

			// 한 줄씩 읽고 첫 단어(명령어)로 나눠서 처리
			// CONN이 먼저 성공해야(userId가 생겨야) 다른 명령을 받는다
			String line;
			while ((line = in.readLine()) != null) {
				String[] p = line.split("\\|");

				switch (p[0]) {
				case MsgType.CONN: // CONN|유저ID
					if (userId != null || p.length != 2) { // 이미 연결됐거나 형식 오류
						sendLine(BAD_FORMAT);
						break;
					}
					room = server.findRoomByUser(p[1]);
					if (room != null && room.connectGame(p[1], this)) {
						userId = p[1];
						sendLine(MsgType.CONN_OK);
					} else {
						sendLine(MsgType.CONN_FAIL + "|" + MsgType.E_NOT_IN_ROOM);
						return; // finally에서 소켓 닫음
					}
					break;

				case MsgType.NOTE_JUDGE: // NOTE_JUDGE|유저ID|판정|개인점수
					if (userId == null || p.length != 4) { // CONN 전이거나 형식 오류
						sendLine(BAD_FORMAT);
						break;
					}
					try {
						room.noteJudge(userId, p[2], Integer.parseInt(p[3]));
					} catch (NumberFormatException e) { // 점수가 숫자가 아님
						sendLine(BAD_FORMAT);
					}
					break;

				default:
					sendLine(BAD_FORMAT);
				}
				
				
			}
		} catch (Exception e) {
			// 연결 끊김 또는 형식 오류
		} finally {
			if (room != null && userId != null) room.disconnectGame(userId, this);
			close();
		}
	}

	public synchronized void sendLine(String line) {
		try {
			out.write(line + "\n"); // 윈도우에서도 \n 으로 통일
			out.flush();
		} catch (IOException e) {
		}
	}

	public void close() {
		try {
			socket.close();
		} catch (IOException e) {
		}
	}
}
