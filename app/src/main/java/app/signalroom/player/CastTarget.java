package app.signalroom.player;

/** A TV or receiver found on the local network that SamPlay can send a stream to. */
record CastTarget(String id, String name, Protocol protocol, String host, String model, Object handle) {
    enum Protocol {
        GOOGLE_CAST("Chromecast"),
        DLNA("Smart TV · DLNA"),
        AIRPLAY("AirPlay");

        final String label;

        Protocol(String label) { this.label = label; }
    }

    String detail() {
        return model.isEmpty() || model.equalsIgnoreCase(name) ? protocol.label : protocol.label + "  ·  " + model;
    }
}
