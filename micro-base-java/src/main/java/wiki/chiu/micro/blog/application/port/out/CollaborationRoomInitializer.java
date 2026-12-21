package wiki.chiu.micro.blog.application.port.out;

public interface CollaborationRoomInitializer {
    boolean initialized(String roomId);

    void initialize(String roomId, String content);
}
