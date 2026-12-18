package com.bytefoss.peekwell;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Which detections alert on the TV, and quiet hours. */
public class SettingsTest {
    private static Set<String> off(String... kinds) {
        return new HashSet<>(Arrays.asList(kinds));
    }

    private static String sample(String... flags) {
        StringBuilder x = new StringBuilder();
        for (String f : flags) x.append("<tt:SimpleItem Value=\"true\" Name=\"").append(f).append("\"/>");
        return x.toString();
    }

    @Test
    public void kindsInOrderOfImportance() {
        assertEquals(Arrays.asList("Person", "Line crossing", "Motion"),
                Onvif.listDetectedLabels(sample("IsMotion", "IsLineCross", "IsPeople")));
        // a detection we don't know goes under its own name, ahead of plain motion
        assertEquals(Arrays.asList("Something new", "Motion"), Onvif.listDetectedLabels(sample("IsMotion", "IsSomethingNew")));
        assertTrue(Onvif.listDetectedLabels("<tev:PullMessagesResponse/>").isEmpty());
    }

    @Test
    public void labelsMatchTheRanking() {
        List<String> labels = Onvif.listLabels();
        assertEquals(Arrays.asList("Person", "Vehicle", "Line crossing", "Intrusion", "Tamper", "Smart event", "Motion"),
                labels);
        for (int i = 1; i < labels.size(); i++) assertTrue(Onvif.rankLabel(labels.get(i - 1)) < Onvif.rankLabel(labels.get(i)));
        // a camera's own detection sits after the ones we know and before plain motion
        assertTrue(Onvif.rankLabel("Smart event") < Onvif.rankLabel("Face"));
        assertTrue(Onvif.rankLabel("Face") < Onvif.rankLabel("Motion"));
    }

    @Test
    public void namesFlagsWeDontKnow() {
        assertEquals("Person", Onvif.getFlagLabel("IsPeople"));
        assertEquals("Motion", Onvif.getFlagLabel("IsMotion"));
        assertEquals("Face", Onvif.getFlagLabel("IsFace"));
        assertEquals("Face found", Onvif.getFlagLabel("IsFaceFound"));
    }

    @Test
    public void learnsDetectionsACameraDidntList() {
        List<String> offered = Arrays.asList("Person", "Smart event", "Motion");
        assertNull(MotionService.chooseLearnedKinds(offered, Collections.singletonList("Person")));
        assertEquals(Arrays.asList("Person", "Smart event", "Face", "Motion"),
                MotionService.chooseLearnedKinds(offered, Arrays.asList("Face", "Motion")));
        // never asked: every kind we know is offered already, nothing to learn
        assertNull(MotionService.chooseLearnedKinds(Collections.emptyList(), Collections.singletonList("Face")));
    }

    @Test
    public void switchedOffKindsGiveWayToTheNext() {
        List<String> k = Arrays.asList("Person", "Line crossing", "Motion");
        assertEquals("Person", Cam.findFirstKindOn(k, off()));
        assertEquals("Line crossing", Cam.findFirstKindOn(k, off("Person")));
        assertEquals("Motion", Cam.findFirstKindOn(k, off("Person", "Line crossing")));
        assertNull("all off: ignored", Cam.findFirstKindOn(k, off("Person", "Line crossing", "Motion")));
        assertEquals("Person", Cam.findFirstKindOn(k, off("Line crossing"))); // a person crossing the line still alerts
    }

    @Test
    public void quietHoursPastMidnight() {
        int from = 23 * 60, to = 7 * 60;
        assertTrue(Cam.isInQuietHours(23 * 60, from, to));
        assertTrue(Cam.isInQuietHours(2 * 60 + 30, from, to));
        assertTrue(Cam.isInQuietHours(6 * 60 + 59, from, to));
        assertFalse("ends at 07:00", Cam.isInQuietHours(7 * 60, from, to));
        assertFalse(Cam.isInQuietHours(14 * 60, from, to));
        assertFalse(Cam.isInQuietHours(22 * 60 + 59, from, to));
    }

    @Test
    public void quietHoursWithinADay() {
        assertTrue(Cam.isInQuietHours(13 * 60, 12 * 60, 14 * 60));
        assertFalse(Cam.isInQuietHours(14 * 60, 12 * 60, 14 * 60));
        assertFalse(Cam.isInQuietHours(11 * 60, 12 * 60, 14 * 60));
        assertFalse("same start and end: never, not always", Cam.isInQuietHours(5 * 60, 600, 600));
    }

    @Test
    public void quietHoursOnlyMakeItQuieter() {
        assertEquals(Cam.VOICE, Cam.chooseSound(Cam.VOICE, false, Cam.MUTE));
        assertEquals(Cam.MUTE, Cam.chooseSound(Cam.VOICE, true, Cam.MUTE));
        assertEquals(Cam.CHIME, Cam.chooseSound(Cam.VOICE, true, Cam.CHIME));
        assertEquals(Cam.CHIME, Cam.chooseSound(Cam.CHIME, true, Cam.CHIME));
        assertEquals("never louder", Cam.MUTE, Cam.chooseSound(Cam.MUTE, true, Cam.CHIME));
    }

    @Test
    public void hhmm() {
        assertEquals("07:00", Cam.formatClock(7 * 60));
        assertEquals("23:30", Cam.formatClock(23 * 60 + 30));
    }

    @Test
    public void personGoesAheadOfWaitingAnnouncements() {
        List<kotlin.Pair<String, String>> waitingAnnouncements = new java.util.ArrayList<>();
        Announcer.addAnnouncementInLine(waitingAnnouncements, "Vehicle", "v");
        Announcer.addAnnouncementInLine(waitingAnnouncements, "Motion", "m");
        Announcer.addAnnouncementInLine(waitingAnnouncements, "Person", "p1");
        Announcer.addAnnouncementInLine(waitingAnnouncements, "Person", "p2");
        Announcer.addAnnouncementInLine(waitingAnnouncements, "Tamper", "t");
        StringBuilder spokenOrder = new StringBuilder();
        for (kotlin.Pair<String, String> announcement : waitingAnnouncements) {
            spokenOrder.append(announcement.getSecond()).append(' ');
        }
        assertEquals("p1 p2 v m t ", spokenOrder.toString());
    }

    @Test
    public void savedLoginsGroupedMostSharedFirst() {
        List<Cam> cams = Arrays.asList(camWithLogin("Front door", "viewer", "one"), camWithLogin("Gate", "admin", "two"),
                camWithLogin("Garage", "viewer", "one"), camWithLogin("New", "", ""), // no login saved: not offered
                camWithLogin("Backyard", "admin", "three"));
        List<kotlin.Pair<kotlin.Pair<String, String>, List<String>>> logins = Cam.listSavedLogins(cams);
        assertEquals(3, logins.size());
        // shared by two cameras, so first
        assertEquals(new kotlin.Pair<>("viewer", "one"), logins.get(0).getFirst());
        assertEquals(Arrays.asList("Front door", "Garage"), logins.get(0).getSecond());
        // same username, different passwords: two logins, the most recently added camera's first
        assertEquals(new kotlin.Pair<>("admin", "three"), logins.get(1).getFirst());
        assertEquals(new kotlin.Pair<>("admin", "two"), logins.get(2).getFirst());
        assertTrue(Cam.listSavedLogins(Collections.<Cam>emptyList()).isEmpty());
    }

    @Test
    public void cameraNamesFitOneLine() {
        assertEquals("Gate", SetupActivityKt.listCameraNames(Collections.singletonList("Gate")));
        assertEquals("Gate and Garage", SetupActivityKt.listCameraNames(Arrays.asList("Gate", "Garage")));
        assertEquals("Gate, Garage and 2 more", SetupActivityKt.listCameraNames(Arrays.asList("Gate", "Garage", "A", "B")));
    }

    private static Cam camWithLogin(String name, String user, String pass) {
        Cam c = new Cam();
        c.name = name;
        c.user = user;
        c.pass = pass;
        return c;
    }

    private static Cam camAt(String host, String id) {
        Cam c = new Cam();
        c.host = host;
        c.deviceId = id;
        c.eventsUrl = "http://" + host.split(":")[0] + ":2020/onvif/service";
        c.streamUrlHd = "rtsp://" + host.split(":")[0] + ":554/stream1";
        c.streamUrlSd = "rtsp://u:p@" + host.split(":")[0] + ":554/stream2"; // a login in the address too
        return c;
    }

    @Test
    public void offersANewAddressWithoutMovingTheCamera() {
        Cam moved = camAt("192.168.1.52", "urn:uuid:aaa");
        Cam unchanged = camAt("192.168.1.60", "urn:uuid:bbb");
        Cam learning = camAt("192.168.1.70", ""); // saved before IDs were learned
        Cam gone = camAt("192.168.1.80", "urn:uuid:ddd"); // not answering discovery at all
        List<kotlin.Triple<String, String, String>> found = Arrays.asList(
                new kotlin.Triple<>("192.168.1.99", "C320WS", "urn:uuid:aaa"),
                new kotlin.Triple<>("192.168.1.60", "C320WS", "urn:uuid:bbb"),
                new kotlin.Triple<>("192.168.1.70:8000", "DS-2CD", "urn:uuid:ccc"));
        List<Cam> result = Cam.applyDiscovery(Arrays.asList(moved, unchanged, learning, gone), found);

        assertEquals(Collections.singletonList(moved), result);
        assertEquals("192.168.1.99", moved.movedTo); // offered, for the user to accept
        assertEquals("192.168.1.52", moved.host); // not moved yet
        assertEquals("rtsp://192.168.1.52:554/stream1", moved.streamUrlHd);
        assertEquals("", unchanged.movedTo);
        assertEquals("urn:uuid:ccc", learning.deviceId); // learned from the camera at its address
        assertEquals("192.168.1.70", learning.host); // only learned, not moved
        assertEquals("", gone.movedTo);

        // found again on the next pass: not offered twice; turned down: not offered again
        assertEquals(Collections.emptyList(), Cam.applyDiscovery(Collections.singletonList(moved), found));
        moved.moveDeclined = moved.movedTo;
        moved.movedTo = "";
        assertEquals(Collections.emptyList(), Cam.applyDiscovery(Collections.singletonList(moved), found));
        assertEquals("", moved.movedTo);
    }

    @Test
    public void anOfferThatNoLongerHoldsIsWithdrawn() {
        Cam c = camAt("192.168.1.52", "urn:uuid:aaa");
        c.movedTo = "192.168.1.99"; // offered on an earlier pass
        // back at its saved address: the offer goes, and so does an address turned down
        c.moveDeclined = "192.168.1.77";
        Cam.applyDiscovery(Collections.singletonList(c), Collections.singletonList(
                new kotlin.Triple<>("192.168.1.52", "C320WS", "urn:uuid:aaa")));
        assertEquals("", c.movedTo);
        assertEquals("", c.moveDeclined);
        // nothing claims its ID any more: withdrawn
        c.movedTo = "192.168.1.99";
        Cam.applyDiscovery(Collections.singletonList(c), Collections.singletonList(
                new kotlin.Triple<>("192.168.1.99", "Phone", "urn:uuid:other")));
        assertEquals("", c.movedTo);
        // another address claims it now: offered there instead
        c.movedTo = "192.168.1.99";
        assertEquals(Collections.singletonList(c), Cam.applyDiscovery(Collections.singletonList(c), Collections.singletonList(
                new kotlin.Triple<>("192.168.1.98", "C320WS", "urn:uuid:aaa"))));
        assertEquals("192.168.1.98", c.movedTo);
    }

    @Test
    public void aDeviceCopyingACamerasIdIsntOffered() {
        // the real camera still answers at its address: a copy elsewhere is ignored
        Cam online = camAt("192.168.1.52", "urn:uuid:aaa");
        assertEquals(Collections.emptyList(), Cam.applyDiscovery(Collections.singletonList(online), Arrays.asList(
                new kotlin.Triple<>("192.168.1.66", "C320WS", "urn:uuid:aaa"),
                new kotlin.Triple<>("192.168.1.52", "C320WS", "urn:uuid:aaa"))));
        // offline, but two addresses claim its ID: can't tell which is the camera
        Cam offline = camAt("192.168.1.52", "urn:uuid:aaa");
        assertEquals(Collections.emptyList(), Cam.applyDiscovery(Collections.singletonList(offline), Arrays.asList(
                new kotlin.Triple<>("192.168.1.66", "C320WS", "urn:uuid:aaa"),
                new kotlin.Triple<>("192.168.1.99", "C320WS", "urn:uuid:aaa"))));
        // an address on the internet is never offered
        assertEquals(Collections.emptyList(), Cam.applyDiscovery(Collections.singletonList(offline), Collections.singletonList(
                new kotlin.Triple<>("203.0.113.9", "C320WS", "urn:uuid:aaa"))));
        assertEquals("", offline.movedTo);
        assertEquals("192.168.1.52", offline.host);
    }

    @Test
    public void localAddressesAreTheHomeNetworkOnes() {
        assertTrue(Cam.isLocalAddress("192.168.1.9"));
        assertTrue(Cam.isLocalAddress("10.0.0.7"));
        assertTrue(Cam.isLocalAddress("172.16.0.1"));
        assertTrue(Cam.isLocalAddress("172.31.255.1"));
        assertTrue(Cam.isLocalAddress("169.254.3.4"));
        assertFalse(Cam.isLocalAddress("172.32.0.1"));
        assertFalse(Cam.isLocalAddress("8.8.8.8"));
        assertFalse(Cam.isLocalAddress("192.169.1.1"));
        assertFalse(Cam.isLocalAddress("192.168.1"));
        assertFalse(Cam.isLocalAddress("192.168.1.300"));
        assertFalse(Cam.isLocalAddress(""));
    }

    @Test
    public void theLoginOnlyGoesToTheCamerasOwnIp() {
        Cam c = camAt("192.168.1.52", "urn:uuid:aaa");
        c.streamUrlHd = "rtsp://evil:x@203.0.113.9:8554/live/main"; // an address the camera gave, somewhere else
        c.streamUrlSd = "rtsp://example.com/sub";
        assertTrue(c.getStreamUrl(true), c.getStreamUrl(true).endsWith("@192.168.1.52:8554/live/main"));
        assertTrue(c.getStreamUrl(false), c.getStreamUrl(false).endsWith("@192.168.1.52/sub"));
        assertFalse(c.getStreamUrl(true).contains("203.0.113.9"));
        c.streamUrlHd = "http://203.0.113.9/live"; // not RTSP: the usual stream on the camera
        assertTrue(c.getStreamUrl(true), c.getStreamUrl(true).endsWith("@192.168.1.52:554/stream1"));
    }

    @Test
    public void pinningKeepsThePortAndPath() {
        assertEquals("http://10.0.0.5:2020/onvif/events", Onvif.pinHost("http://203.0.113.9:2020/onvif/events", "10.0.0.5"));
        assertEquals("rtsp://10.0.0.5:554/a@b", Onvif.pinHost("rtsp://u:p@cam.example:554/a@b", "10.0.0.5"));
        assertEquals("http://10.0.0.5", Onvif.pinHost("http://[2001:db8::1]", "10.0.0.5"));
        assertEquals("http://10.0.0.5/x?y=1", Onvif.pinHost("http://1.2.3.4/x?y=1", "10.0.0.5"));
        assertEquals("", Onvif.pinHost("", "10.0.0.5"));
        assertEquals("", Onvif.pinHost("not a url", "10.0.0.5"));
        // a login with an unencoded / in it
        assertEquals("rtsp://10.0.0.5:554/Streaming/Channels/101",
                Onvif.pinHost("rtsp://admin:pa/ss@192.168.1.9:554/Streaming/Channels/101", "10.0.0.5"));
    }

    @Test
    public void movingKeepsOtherNumbersInTheAddressesAlone() {
        Cam c = camAt("10.0.0.5", "urn:uuid:x");
        c.streamUrlHd = "rtsp://10.0.0.5:554/10.0.0.5/live"; // a path that happens to contain the IP stays
        c.moveTo("10.0.0.50");
        assertEquals("rtsp://10.0.0.50:554/10.0.0.5/live", c.streamUrlHd);
        assertEquals("10.0.0.50", c.host);
    }
}
