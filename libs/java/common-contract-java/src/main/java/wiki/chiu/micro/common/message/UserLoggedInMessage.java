package wiki.chiu.micro.common.message;

/** Auth emits occurredAt as Unix epoch milliseconds after successful authentication. */
public record UserLoggedInMessage(String eventId, long userId, String loginType, long occurredAt) {
}
