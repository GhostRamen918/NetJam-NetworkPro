package server;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.Socket;

import protocol.ErrorMsg;
import protocol.Msg;
import protocol.MsgType;
import protocol.ReadyMsg;
import protocol.RoomCreateMsg;
import protocol.RoomJoinMsg;
import protocol.SelectInstMsg;

// 제어 소켓 - 클라이언트 한 명당 하나 (객체 스트림)
public class ControlHandler implements Runnable {

	private GameServer server;
	private Socket socket;
	private ObjectOutputStream out;
	private ObjectInputStream in;
	private Room room; 
	private String userId; // 입장하면 설정됨

	public ControlHandler(GameServer server, Socket socket) {
		this.server = server;
		this.socket = socket;
	}

	@Override
	public void run() {
		try {
			// Output을 먼저 만들고 flush 해야 함 (Input 먼저 만들면 서로 기다리다 멈춤)
			out = new ObjectOutputStream(socket.getOutputStream());
			out.flush();
			in = new ObjectInputStream(socket.getInputStream());

			while (true) {
				Msg msg = (Msg) in.readObject();
				server.log("[제어] 받음: " + msg.getType() + " (" + msg.getUserId() + ")");
				handle(msg);
			}
		} catch (IOException | ClassNotFoundException e) {
			// 연결 끊김
		} finally {
			leaveRoom(); // 연결이 끊기면 방에서 내보내기
			close();
		}
	}

	private void handle(Msg msg) {
		switch (msg.getType()) {
		// 방 목록 요청 → 지금 있는 방들 보내기
		case MsgType.ROOM_LIST_REQ:
			send(server.roomList());
			break;

		// 방 만들기 → 새 방을 만들고 만든 사람을 방장으로 입장
		case MsgType.ROOM_CREATE: {
			RoomCreateMsg m = (RoomCreateMsg) msg;
			if (room != null) { // 이미 방에 들어가 있으면 거부
				send(new ErrorMsg(MsgType.ROOM_JOIN_FAIL, m.getUserId(), MsgType.E_ALREADY_IN_ROOM, "이미 방에 들어와 있어요."));
				break;
			}
			String title = m.getTitle() == null ? "" : m.getTitle().trim();
			if (title.isEmpty() || title.length() > 24) {
				send(new ErrorMsg(MsgType.ROOM_JOIN_FAIL, m.getUserId(), MsgType.E_INVALID_NAME, "방 이름을 1~24자로 입력해 주세요."));
				break;
			}
			Room r = server.createRoom(title);
			if (r.join(this, m.getUserId(), m.getNickname())) {
				userId = m.getUserId();
				room = r;
			} else {
				server.removeRoom(r.getRoomId()); // 입장 실패하면 빈 방 지우기
			}
			break;
		}

		// 방 입장 → 방 번호로 찾아서 입장
		case MsgType.ROOM_JOIN: {
			RoomJoinMsg m = (RoomJoinMsg) msg;
			if (room != null) {
				send(new ErrorMsg(MsgType.ROOM_JOIN_FAIL, m.getUserId(), MsgType.E_ALREADY_IN_ROOM, "이미 방에 들어와 있어요."));
				break;
			}
			Room r = server.findRoom(m.getRoomId());
			if (r == null) { // 없는 방이면 실패 메시지
				send(new ErrorMsg(MsgType.ROOM_JOIN_FAIL, m.getUserId(), MsgType.E_NO_SUCH_ROOM, "방을 찾을 수 없어요. 방 목록을 새로고침해 주세요."));
				break;
			}
			if (r.join(this, m.getUserId(), m.getNickname())) {
				userId = m.getUserId();
				room = r;
			}
			break;
		}

		case MsgType.ROOM_EXIT:
			leaveRoom();
			close(); // 명세서대로 퇴장하면 소켓 종료
			break;

		case MsgType.SELECT_INST:
			if (room != null) room.selectInst(userId, ((SelectInstMsg) msg).getInst());
			break;
		case MsgType.READY_TOGGLE:
			if (room != null) room.setReady(userId, ((ReadyMsg) msg).isReady());
			break;

		default:
			server.log("아직 처리 안 하는 메시지: " + msg.getType());
		}
	}

	// 방에서 나가기 (마지막 사람이면 방 삭제)
	private void leaveRoom() {
		if (room == null) return;
		room.leave(userId);
		if (room.isEmpty()) server.removeRoom(room.getRoomId());
		room = null;
		userId = null;
	}

	// 여러 스레드에서 보낼 수 있어서 synchronized
	public synchronized void send(Msg msg) {
		try {
			out.reset(); // 이전에 보낸 객체 기억 지우기 (안 하면 바뀐 값이 안 감)
			out.writeObject(msg);
			out.flush();
		} catch (IOException e) {
			server.log("[제어] 보내기 실패: " + e.getMessage());
		}
	}

	public void close() {
		try {
			socket.close();
		} catch (IOException e) {
		}
	}
}
