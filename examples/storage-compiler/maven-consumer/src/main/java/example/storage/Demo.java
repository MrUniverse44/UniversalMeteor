package example.storage;

public class Demo {
    public static void main(String... args) {
        var player = new SuitPlayerEntity("Justin", "test-uuid");
        player.setRank("vip");
        player.setOnline(true);
        player.setWins(10);
        var generated = SuitPlayerEntity.builder()
            .username("Builder")
            .uuid("test-builder")
            .currentServer("lobby")
            .online(true)
            .build();
        var full = new SuitPlayerEntity(
            "Full",
            "test-full",
            "admin",
            false,
            "lobby",
            null,
            null,
            13L,
            2,
            1,
            "survival"
        );
        if (!player.getUsername().equals("Justin")
            || !player.getRank().equals("vip")
            || !player.isOnline()
            || player.getWins() != 10
            || !generated.getRank().equals("player")
            || !generated.isOnline()
            || !generated.getCurrentServer().equals("lobby")
            || !full.getRank().equals("admin")
            || full.getPlayTime() != 13L) {
            throw new AssertionError();
        }
        System.out.println("MeteorStorage accessors, constructors and builder working.");
    }
}
