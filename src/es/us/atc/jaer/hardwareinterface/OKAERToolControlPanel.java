package es.us.atc.jaer.hardwareinterface;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.io.File;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;

/** Controls for the currently opened OKAERTool interface. */
public class OKAERToolControlPanel extends JPanel {
    private final OpalKellyFX3Monitor monitor;
    private final JCheckBox portA = new JCheckBox("A");
    private final JCheckBox portB = new JCheckBox("B");
    private final JCheckBox portC = new JCheckBox("C");
    private final JRadioButton idle = new JRadioButton("IDLE");
    private final JRadioButton monitorMode = new JRadioButton("MONITOR");
    private final JRadioButton pass = new JRadioButton("PASS");
    private final JButton apply = new JButton("Apply");
    private final JButton configure = new JButton("Load Cascade NAS configuration...");
    private final JComboBox<String> configPort = new JComboBox<>(new String[]{"A", "B", "C"});
    private final JLabel status = new JLabel(" ");

    public OKAERToolControlPanel(OpalKellyFX3Monitor monitor) {
        this.monitor = monitor;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        JPanel inputs = new JPanel(new FlowLayout(FlowLayout.LEFT));
        inputs.add(new JLabel("Input ports:"));
        inputs.add(portA);
        inputs.add(portB);
        inputs.add(portC);
        add(inputs);
        JPanel modes = new JPanel(new FlowLayout(FlowLayout.LEFT));
        ButtonGroup group = new ButtonGroup();
        for (JRadioButton button : new JRadioButton[]{idle, monitorMode, pass}) {
            group.add(button);
            modes.add(button);
        }
        modes.add(apply);
        add(modes);
        JPanel config = new JPanel(new FlowLayout(FlowLayout.LEFT));
        config.add(new JLabel("CONF port:"));
        config.add(configPort);
        config.add(configure);
        add(config);
        add(new JLabel("SEQUENCER: not yet available"));
        JPanel statusPanel = new JPanel(new BorderLayout());
        statusPanel.add(status, BorderLayout.CENTER);
        add(statusPanel);
        refresh();

        apply.addActionListener(e -> {
            int mask = (portA.isSelected() ? OpalKellyFX3Monitor.PORT_A : 0)
                    | (portB.isSelected() ? OpalKellyFX3Monitor.PORT_B : 0)
                    | (portC.isSelected() ? OpalKellyFX3Monitor.PORT_C : 0);
            OpalKellyFX3Monitor.OperationMode mode = idle.isSelected() ? OpalKellyFX3Monitor.OperationMode.IDLE
                    : pass.isSelected() ? OpalKellyFX3Monitor.OperationMode.PASS
                    : OpalKellyFX3Monitor.OperationMode.MONITOR;
            runOperation(() -> monitor.setOperationMode(mode, mask));
        });
        configure.addActionListener(e -> {
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("Select Cascade NAS JSON configuration");
            chooser.setFileFilter(new FileNameExtensionFilter("JSON files (*.json)", "json"));
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                File file = chooser.getSelectedFile();
                int port = 1 << configPort.getSelectedIndex();
                runOperation(() -> monitor.configureCascadeNas(file, port));
            }
        });
    }

    @FunctionalInterface
    private interface Operation {
        void run() throws HardwareInterfaceException;
    }

    private void runOperation(Operation operation) {
        setControlsEnabled(false);
        status.setText("Working...");
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws HardwareInterfaceException {
                operation.run();
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                    status.setText("Done");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    status.setText("Interrupted");
                    JOptionPane.showMessageDialog(OKAERToolControlPanel.this, ex.toString(), "OKAERTool", JOptionPane.ERROR_MESSAGE);
                } catch (ExecutionException ex) {
                    status.setText("Operation failed");
                    JOptionPane.showMessageDialog(OKAERToolControlPanel.this, ex.getCause().toString(), "OKAERTool", JOptionPane.ERROR_MESSAGE);
                } finally {
                    refresh();
                    setControlsEnabled(true);
                }
            }
        }.execute();
    }

    private void refresh() {
        int mask = monitor.getInputsMask();
        portA.setSelected((mask & OpalKellyFX3Monitor.PORT_A) != 0);
        portB.setSelected((mask & OpalKellyFX3Monitor.PORT_B) != 0);
        portC.setSelected((mask & OpalKellyFX3Monitor.PORT_C) != 0);
        switch (monitor.getOperationMode()) {
            case IDLE: idle.setSelected(true); break;
            case MONITOR: monitorMode.setSelected(true); break;
            case PASS: pass.setSelected(true); break;
        }
    }

    private void setControlsEnabled(boolean enabled) {
        portA.setEnabled(enabled);
        portB.setEnabled(enabled);
        portC.setEnabled(enabled);
        idle.setEnabled(enabled);
        monitorMode.setEnabled(enabled);
        pass.setEnabled(enabled);
        apply.setEnabled(enabled);
        configure.setEnabled(enabled);
        configPort.setEnabled(enabled);
    }
}
