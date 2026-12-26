package io.relay.app.net.lan;

/** What Relay may ask of its LAN helper, and all the helper does. See LanHelper. */
interface ILanHelper {
    /** The transaction code is Shizuku's: its server calls it to end the process. */
    void destroy() = 16777114;

    /** Where Relay's endpoint and pairing door are on loopback, and what the door wants to hear. */
    void open(int endpointPort, int doorPort, in byte[] token) = 1;

    /** Stands on exactly these addresses of the phone. Returns the ones it holds. */
    String[] listen(in String[] addresses) = 2;

    /** Broadcasts one beacon per address, and answers probes with it until the next call. */
    void announce(in String[] addresses, in String[] beacons, boolean leaving) = 3;

    /** The PC whose packets reach Relay from this loopback port, or null. */
    String pcBehind(int flowPort) = 4;
}
