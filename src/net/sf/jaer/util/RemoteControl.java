/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */
package net.sf.jaer.util;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.prefs.Preferences;

import net.sf.jaer.JaerConstants;
/**
 * Remote control via a datagram connection. Listeners add themselves with a command string and list of arguments.
 * Remote control builds a parser and returns calls the appropriate listener. The listener can access the arguments by name.
 * A remote client can connect to the UDP port and obtain a list of commands with the help command.
 * Using, for example, netcat (or nc.exe on Windows), a session might look as follows (the -u means use UDP connection)
 * <pre>
 * >nc -u localhost 8995

> ?
? is unknown command - type help for help
> help
Available commands are
setifoll bitvalue - Set the bitValue of IPot foll
setidiffoff bitvalue - Set the bitValue of IPot diffOff
seticas bitvalue - Set the bitValue of IPot cas
setidiffon bitvalue - Set the bitValue of IPot diffOn
setirefr bitvalue - Set the bitValue of IPot refr
setipux bitvalue - Set the bitValue of IPot puX
setipuy bitvalue - Set the bitValue of IPot puY
setireqpd bitvalue - Set the bitValue of IPot reqPd
setireq bitvalue - Set the bitValue of IPot req
setiinjgnd bitvalue - Set the bitValue of IPot injGnd
setidiff bitvalue - Set the bitValue of IPot diff
setipr bitvalue - Set the bitValue of IPot Pr
>
 *
 * </pre>
 *
 * Commands are added to an object as shown next; getRemoteControl accesses in this example the Chip's built-in RemoteControl.
 * This object implements RemoteControlled. It adds a single command "setbufferbias".
 * <pre>
 *                 if (getRemoteControl() != null) {
getRemoteControl().addCommandListener(this, "setbufferbias bitvalue", "Sets the buffer bias value");
}
</pre>
 * This RemoteControlled implements the processRemoteControlCommand method like this; processRemoteControlCommand returns a String which contains the results.
 * <pre>
 *            public String processRemoteControlCommand(RemoteControlCommand command, String input) {
String[] tok = input.split("\\s");
if (tok.length < 2) {
return "bufferbias " + getValue()+"\n";
} else {
try {
int val = Integer.parseInt(tok[1]);
setValue(val);
} catch (NumberFormatException e) {
return "?\n";
}

}
return "bufferbias " + getValue()+"\n";
}
 * </pre>
 *
 *
 *
 * @author tobi
 */
public class RemoteControl /* implements RemoteControlled */{
    /** Max length of remote control packet in bytes. */
    public static final int MAX_COMMAND_LENGTH_BYTES = 8196;
    private static Logger log = Logger.getLogger("net.sf.jaer");
    /** The default UDP local port for the Chip RemoteControl. */
    public static final int PORT_DEFAULT = 8995;
    /** Default UDP port for AEViewer remote control (Chip uses {@link #PORT_DEFAULT}). */
    public static final int PORT_DEFAULT_VIEWER = 8997;
    public static final String PREF_ENABLED = "remoteControlEnabled";
    public static final String PREF_VIEWER_PORT = "remoteControlPort";
    public static final String PREF_CHIP_PORT = "chipRemoteControlPort";

    /** Preferences live on the AEViewer node so Chip and AEViewer share one flag/ports. */
    public static Preferences prefsNode() {
        return JaerConstants.PREFS_ROOT.node("AEViewer");
    }

    /**
     * True when this process was started with {@code -Djaer.remoteControl=true}
     * or the stored preference is on. The system property does not change the preference.
     */
    public static boolean isEnabledPref() {
        if (Boolean.parseBoolean(System.getProperty("jaer.remoteControl", "false"))) {
            return true;
        }
        return prefsNode().getBoolean(PREF_ENABLED, false);
    }

    public static void setEnabledPref(boolean enabled) {
        prefsNode().putBoolean(PREF_ENABLED, enabled);
    }

    public static int getViewerPortPref() {
        return prefsNode().getInt(PREF_VIEWER_PORT, PORT_DEFAULT_VIEWER);
    }

    public static void setViewerPortPref(int port) {
        prefsNode().putInt(PREF_VIEWER_PORT, clampPort(port));
    }

    public static int getChipPortPref() {
        return prefsNode().getInt(PREF_CHIP_PORT, PORT_DEFAULT);
    }

    public static void setChipPortPref(int port) {
        prefsNode().putInt(PREF_CHIP_PORT, clampPort(port));
    }

    public static int clampPort(int port) {
        if (port < 1) {
            return 1;
        }
        if (port > 65535) {
            return 65535;
        }
        return port;
    }
    private int port;
    private HashMap<String,RemoteControlled> controlledMap = new HashMap<String,RemoteControlled>();
    private HashMap<String,RemoteControlCommand> cmdMap = new HashMap<String,RemoteControlCommand>();
    private HashMap<String,String> descriptionMap = new HashMap<String,String>();
    private DatagramSocket datagramSocket;
    private final String HELP = "help";
    public final String PROMPT = "> ";
    private boolean promptEnabled = true;
    private Thread T;
    private static final int MAX_WARNINGS=2;
    private int warningCount=0;
    /** After the first INFO log of a command type, suppress repeats of that type for this long. */
    private static final int RECEIVED_LINE_LOG_INTERVAL_MS = 15000;
    /** Cap on distinct command types tracked for receive-line log suppression. */
    private static final int RECEIVED_LINE_LOG_MAX_TYPES = 32;

    /** Makes a new RemoteControl on the default port */
    public RemoteControl () throws SocketException{
        this(PORT_DEFAULT);
    }

    /** Creates a new instance.
     *
     * @param port the UDP port number this RemoteControl listens on.
     *
     */
    public RemoteControl (int port) throws SocketException{
        this.port = port;
        try{
            datagramSocket = new DatagramSocket(port);
        } catch ( SocketException e ){
            throw new SocketException(e + " on port " + port);
        }
        log.fine("Constructed uninitialized and empty " + this);
        ( T = new RemoteControlDatagramSocketThread() ).start();
    }

    @Override
	public String toString (){
        return "RemoteControl on port=" + port;
    }

    public void close (){
        RemoteControlDiscovery.unregister(this);
        datagramSocket.close();
        try{
            T.join(1000);
        } catch ( InterruptedException ex ){
            log.warning("join for waiting for socket close interrupted");
        }
    }


    // TODO add removeCommandListener method

    /** Objects that want to receive commands should add themselves here with a
     * command string and command description (for showing help).
     *
     * @param remoteControlled the remote controlled object.
     * @param cmd a string such as "setipr bitvalue". "setipr" is the command
     * and the RemoteControlled is responsible for parsing the rest of the line.
     * @param description for showing help.
     */
    public void addCommandListener (RemoteControlled remoteControlled,String cmd,String description){
        RemoteControlCommand command = new RemoteControlCommand(cmd,description);
        String cmdKey = command.getCmdName();
        if ( cmdMap.containsKey(cmdKey) && (warningCount++<MAX_WARNINGS)){
            log.fine("remote control commands already contains command " + cmdKey + ", replacing existing command with " + cmd + ": " + description);
            if(warningCount>=MAX_WARNINGS) {
				log.fine("suppressing further warnings about replacing commands");
			}
        }
        cmdMap.put(cmdKey,command);
        controlledMap.put(cmdKey,remoteControlled);
        descriptionMap.put(cmdKey,description);
    }

    public String getHelp (){
        StringBuffer s = new StringBuffer("Available commands are\n");
        Map<String,RemoteControlled> sortedMap = new TreeMap(cmdMap);
        for ( Entry e:sortedMap.entrySet() ){
            RemoteControlCommand c = (RemoteControlCommand)e.getValue();
            s.append(String.format("%s - %s\n",c.getCmd(),c.getDescription()));
        }
        return s.toString();
    }

    /**
     * {@code json help} body: {@code {"ok":true,"value":[{"name","usage","description"}, ...]}}.
     * Drops commands from the end if the datagram would exceed {@link RemoteResult#MAX_JSON_BYTES}.
     */
    public String jsonHelp() {
        List<Map<String, String>> all = new ArrayList<>();
        Map<String, RemoteControlCommand> sorted = new TreeMap<>(cmdMap);
        for (RemoteControlCommand c : sorted.values()) {
            Map<String, String> item = new LinkedHashMap<>();
            item.put("name", c.getCmdName());
            item.put("usage", c.getCmd() == null ? c.getCmdName() : c.getCmd());
            String desc = descriptionMap.get(c.getCmdName());
            item.put("description", desc == null ? "" : desc);
            all.add(item);
        }
        List<Map<String, String>> view = all;
        String json = RemoteResult.ok(view).toJson();
        while (json.getBytes(StandardCharsets.UTF_8).length > RemoteResult.MAX_JSON_BYTES && !view.isEmpty()) {
            if (view == all) {
                view = new ArrayList<>(all);
            }
            view.remove(view.size() - 1);
            json = RemoteResult.ok(view).withTruncated(true).toJson();
        }
        return json;
    }

    /**
     * @return the port
     */
    public int getPort (){
        return port;
    }
    private class RemoteControlDatagramSocketThread extends Thread{
        DatagramPacket packet;
        private String CHARSET="UTF8";
        /** Per command-type last INFO log time and suppressed-repeat count. */
        private final HashMap<String, ReceivedLineLog> receivedLineLogs = new HashMap<>();

        RemoteControlDatagramSocketThread (){
            setName("RemoteControlDatagramSocketThread");
        }

        @Override
        public void run (){
            while ( true ){
                try{
                    packet = new DatagramPacket(new byte[ MAX_COMMAND_LENGTH_BYTES ],MAX_COMMAND_LENGTH_BYTES);
                    datagramSocket.receive(packet);
                    InputStream is = new ByteArrayInputStream(packet.getData(),0,packet.getLength());
                    byte[] b=new byte[packet.getLength()];
                    is.read(b);
//                    ByteArrayOutputStream bos=new ByteArrayOutputStream(b.length+10);
//                    boolean showedWarning=false;
//                    StringBuilder deb1=new StringBuilder(), deb2=new StringBuilder();
//                    for(int i=0;i<b.length;i++){
//
//                        deb1.append((char)b[i]+"    ");
//                        deb2.append(HexString.toString(b[i])+" ");
//                        // all kinds of machinations here to make sure to warn the sender that they have possibly sent a java string escape
//                        // sequence as part of their command!
////                        if((0xff&b[i])==0x5c){ // backslash
////                            bos.write(b[i]);
////                            bos.write(b[i]);
////                            if(!showedWarning){
////                            StringBuilder sb=new StringBuilder("WARNING: Received command line contains at least one \"\\\" at position "+i+" - this backslash could be interpreted as escape sequence; replace with \"/\" for file separation:\n"+new String(b));
////                            for(int j=0;j<i;j++){
////                                sb.append(" ");
////                            }
////                            sb.append("^");
////                            log.warning(sb.toString());
////                            echo(sb.toString()+"\n");
////                            showedWarning=true;
////                            }
////                        }else{
//                            bos.write(b[i]);
////                        }
//                    }
//                    System.out.println(deb1.toString());
//                    System.out.println(deb2.toString());
//                    String line=new String(bos.toByteArray());
                    String line = new String(b, StandardCharsets.UTF_8);
                    if(line.endsWith("\n")){
                        line=line.substring(0,line.length()-1);
                    }
//                    char[] c=new char[b.length];
//                    for(int i=0;i<b.length;i++){
//                        c[i]=(char)b[i];
//                    }

//                    String line=new String(c);
//                    StringBuilder sb=new StringBuilder();
//                    for(int i=0;i<b.length;i++){
//                        sb.append((char)b[i]);
//                    }
//                    String line = sb.toString(); //new String(b,CHARSET); // .toLowerCase();
//                    line.replaceAll("\n","\\n");
                    logReceivedLine(line);
                    parseAndDispatchCommand(line);

                } catch ( SocketException e ){
                    log.info("closed " + this);
                    break;
                } catch ( IOException ex ){
                    log.warning(ex.toString());
                    break;
                }

            }
        }

        private void parseAndDispatchCommand (String line) throws IOException{
            if ( (line == null) || (line.length() == 0) ){
                echo(PROMPT);
                return;
            }
            boolean jsonMode = false;
            String dispatch = line;
            if (dispatch.equals("json") || dispatch.startsWith("json ") || dispatch.startsWith("json\t")) {
                jsonMode = true;
                dispatch = dispatch.substring(4).trim();
                if (dispatch.isEmpty()) {
                    echo(RemoteResult.fail("not enough arguments").toJson());
                    return;
                }
            }
            if ( dispatch.startsWith(HELP) ){
                String help = getHelp();
                log.info(help);
                if (jsonMode) {
                    echo(jsonHelp());
                } else {
                    String payload = help;
                    if (help.getBytes(StandardCharsets.UTF_8).length > RemoteResult.MAX_JSON_BYTES) {
                        payload = RemoteResult.truncateUtf8(help, RemoteResult.MAX_JSON_BYTES - 20) + "\nhelp truncated\n";
                    }
                    echo(payload + PROMPT);
                }
                return;
            }
            String[] tokens = dispatch.split("\\s");
            String cmdTok = tokens[0];
            if ( (cmdTok == null) || (cmdTok.length() == 0) ){
                if (jsonMode) {
                    echo(RemoteResult.fail("not enough arguments").toJson());
                }
                return;
            }
            if ( !cmdMap.containsKey(cmdTok) ){
                String s=String.format("%s is unknown command - send %s for help.\n"
                        + "This RemoteControl is on port %d. You may be using the wrong UDP port. Check the console output for other ports.\n" +
                        "%s\n",dispatch,HELP,port,PROMPT);
                log.warning(s);
                if (jsonMode) {
                    echo(RemoteResult.fail(cmdTok + " is unknown command").toJson());
                } else {
                    echo(s);
                }
                return;
            }
            RemoteControlled controlled = controlledMap.get(cmdTok);
            Object raw = controlled.processRemoteControlCommand(cmdMap.get(cmdTok), dispatch);
            if (jsonMode) {
                RemoteResult result = raw instanceof RemoteResult rr
                        ? rr
                        : RemoteResult.fromLegacy(raw == null ? null : raw.toString());
                echo(result.toJson());
                return;
            }
            String response;
            if (raw instanceof RemoteResult rr) {
                response = rr.legacyText();
            } else {
                response = raw == null ? null : raw.toString();
            }
            if ( response != null ){
                if ( !( response.endsWith("\n") ) ){
                    response = response + "\n";
                }
                echo(response + PROMPT);
            } else{
                if ( promptEnabled ){
                    echo(PROMPT);
                }
            }
        }

        private void echo (String s) throws IOException{
            if ( (s == null) || (s.length() == 0) ){
                return;
            }
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            DatagramPacket echogram = new DatagramPacket(b,b.length);
            echogram.setSocketAddress(new InetSocketAddress(packet.getAddress(),packet.getPort()));
            datagramSocket.send(echogram);
        }

        /**
         * INFO-log a received command, then suppress further INFO lines of the
         * same command type for {@link #RECEIVED_LINE_LOG_INTERVAL_MS}. Type is
         * the first token, or the token after {@code json}. Map size is capped.
         */
        private void logReceivedLine(String line) {
            if (!log.isLoggable(Level.INFO)) {
                return;
            }
            String type = receivedLineType(line);
            ReceivedLineLog state = receivedLineLogs.get(type);
            if (state == null) {
                if (receivedLineLogs.size() >= RECEIVED_LINE_LOG_MAX_TYPES) {
                    type = "*";
                    state = receivedLineLogs.get(type);
                }
                if (state == null) {
                    state = new ReceivedLineLog();
                    receivedLineLogs.put(type, state);
                }
            }
            long now = System.currentTimeMillis();
            if (state.lastLogMs != 0L && (now - state.lastLogMs) < RECEIVED_LINE_LOG_INTERVAL_MS) {
                state.suppressed++;
                return;
            }
            if (state.suppressed > 0) {
                log.info("received line \"" + line + "\" (suppressed " + state.suppressed
                        + " more \"" + type + "\")");
                state.suppressed = 0;
            } else {
                log.info("received line \"" + line + "\"");
            }
            state.lastLogMs = now;
        }
    }

    /** Last INFO log time and count of suppressed repeats for one command type. */
    private static final class ReceivedLineLog {
        long lastLogMs;
        int suppressed;
    }

    /**
     * Command type for receive-line logging: first token, or the token after
     * a leading {@code json}. Empty if the line has no token.
     */
    static String receivedLineType(String line) {
        if (line == null || line.isEmpty()) {
            return "";
        }
        int n = line.length();
        int i = 0;
        while (i < n && line.charAt(i) <= ' ') {
            i++;
        }
        int start = i;
        while (i < n && line.charAt(i) > ' ') {
            i++;
        }
        if (start == i) {
            return "";
        }
        if ((i - start) == 4
                && line.charAt(start) == 'j'
                && line.charAt(start + 1) == 's'
                && line.charAt(start + 2) == 'o'
                && line.charAt(start + 3) == 'n') {
            while (i < n && line.charAt(i) <= ' ') {
                i++;
            }
            int start2 = i;
            while (i < n && line.charAt(i) > ' ') {
                i++;
            }
            if (start2 < i) {
                return line.substring(start2, i);
            }
            return "json";
        }
        return line.substring(start, i);
    }
    // debug

    public static void main (String[] args) throws SocketException{
        RemoteControl remoteControl = new RemoteControl(10000);
        CommandProcessor processor = new CommandProcessor();
        remoteControl.addCommandListener(processor,"startlogging","start logging doit");
        remoteControl.addCommandListener(processor,"doit thismanytimes","i am doit");
        remoteControl.addCommandListener(processor,"dd","i am dd");
        remoteControl.addCommandListener(processor,"dd","i am dd also");
        remoteControl.addCommandListener(new RemoteControlled(){
            @Override
			public String processRemoteControlCommand (RemoteControlCommand command,String input){
                return "got bogus";
            }
        },"bogus","bogus description");
    }
}
class CommandProcessor implements RemoteControlled{
    @Override
	public String processRemoteControlCommand (RemoteControlCommand command,String line){
        String[] tokens = line.split("\\s");
        try{
            if ( command.getCmdName().equals("doit") ){
                if ( tokens.length < 2 ){
                    return "not enough arguments\n";
                }
                int val = Integer.parseInt(tokens[1]);
            } else if ( command.getCmdName().equals("dd") ){
                return "got dd\n";
            } else {
                StringBuilder sb=new StringBuilder();
                sb.append("got cmd=\"" + command.getCmd()+"\" line=\""+line+"\" tokens=");
                for(String s:tokens){
                    sb.append("\n"+s);
                }
                return sb.toString();
            }
        } catch ( Exception e ){
            return e.toString() + "\n";
        }
        return null;
    }
}