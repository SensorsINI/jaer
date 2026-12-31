/*
 * Copyright (C) 2024 tobid.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston,
 * MA 02110-1301  USA
 */
package net.sf.jaer;

import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import javax.swing.AbstractAction;
import javax.swing.ActionMap;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.InputMap;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import net.sf.jaer.JaerUpdaterInstall4j.UpdateMethod;
import net.sf.jaer.util.MessageWithLink;
import net.sf.jaer.util.WindowSaver.DontRestore;

/**
 *
 * @author tobid
 */
public class JaerUpdaterInstall4jDialog extends javax.swing.JDialog implements DontRestore{
    JaerUpdaterInstall4j updater;
    ButtonGroup checkFreqGroup;

    /**
     * A return status code - returned if Cancel button has been pressed
     */
    public static final int RET_CANCEL = 0;
    /**
     * A return status code - returned if OK button has been pressed
     */
    public static final int RET_OK = 1;

    /**
     * Creates new form NewOkCancelDialog
     */
    public JaerUpdaterInstall4jDialog(java.awt.Frame parent, JaerUpdaterInstall4j updater, MessageWithLink msg) {
        this(parent, updater, msg, false);
    }

    public JaerUpdaterInstall4jDialog(java.awt.Frame parent, JaerUpdaterInstall4j updater, MessageWithLink msg, boolean updateAvailable) {
        this(parent, updater, msg, updateAvailable, updater.updateMethod());
    }

    JaerUpdaterInstall4jDialog(java.awt.Frame parent, JaerUpdaterInstall4j updater, MessageWithLink msg,
            boolean updateAvailable, UpdateMethod method) {
        super(parent, false);
        initComponents();
        setTitle("jAER update check result");
        msgPanel.add(msg,BorderLayout.CENTER);
        boolean offerDownload = updateAvailable && method == UpdateMethod.INSTALL4J;
        downloadInstallB.setVisible(offerDownload);
        if (offerDownload) {
            getRootPane().setDefaultButton(downloadInstallB);
        } else if (updateAvailable && method == UpdateMethod.APT) {
            setTitle("Update jAER using APT");
            JButton apt = new JButton("Update with APT");
            apt.addActionListener(e -> startAptUpdate(apt));
            msgPanel.add(apt, BorderLayout.NORTH);
            msgPanel.add(aptCommandPanel(), BorderLayout.SOUTH);
            // The form editor packs an empty panel before the message and command are added.
            msgPanel.setMinimumSize(msgPanel.getPreferredSize());
            pack();
        }

        // Close the dialog when Esc is pressed
        String cancelName = "cancel";
        InputMap inputMap = getRootPane().getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), cancelName);
        ActionMap actionMap = getRootPane().getActionMap();
        actionMap.put(cancelName, new AbstractAction() {
            public void actionPerformed(ActionEvent e) {
                doClose(RET_CANCEL);
            }
        });
        
        this.updater=updater;
        checkFreqGroup=new ButtonGroup();
        for(JaerUpdaterInstall4j.CheckFreq freq: JaerUpdaterInstall4j.CheckFreq.values()){
            JRadioButton b=new JRadioButton(freq.toString());
            b.addActionListener((ActionEvent evt) -> {
                updater.storePreferredCheckFrequency(freq);
            });
            checkFreqGroup.add(b);
            checkFreqP.add(b);
            if(freq==updater.getPreferredCheckFrequency()){
                b.setSelected(true);
            }else{
                b.setSelected(false);
            }
        }
        setLocationRelativeTo(parent);
        revalidate();

    }

    private void startAptUpdate(JButton button) {
        button.setEnabled(false);
        Thread.ofVirtual().start(() -> {
            try {
                Process helper = new ProcessBuilder("/usr/lib/jaer/update",
                        Long.toString(ProcessHandle.current().pid()))
                        .redirectError(ProcessBuilder.Redirect.INHERIT).start();
                try (var reader = helper.inputReader()) {
                    // The desktop helper confirms a real candidate and obtains explicit
                    // consent before requesting shutdown. It waits for our PID to exit.
                    if ("QUIT".equals(reader.readLine())) {
                        System.exit(0);
                    }
                }
                if (helper.waitFor() != 0) {
                    throw new IOException("Desktop updater exited with status " + helper.exitValue());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this,
                        "Could not start the desktop updater. Use the APT command or the .deb link.\n" + e,
                        "Update jAER", JOptionPane.ERROR_MESSAGE));
            } finally {
                SwingUtilities.invokeLater(() -> button.setEnabled(true));
            }
        });
    }

    static JPanel aptCommandPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 0));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 0, 4, 0));
        JTextField command = new JTextField(JaerUpdaterInstall4j.APT_UPDATE_COMMAND);
        command.setFont(new Font(Font.MONOSPACED, Font.PLAIN, command.getFont().getSize()));
        command.setColumns(JaerUpdaterInstall4j.APT_UPDATE_COMMAND.length() + 1);
        command.setEditable(false);
        command.getAccessibleContext().setAccessibleName("APT upgrade command");
        JButton copy = new JButton("Copy APT command");
        copy.addActionListener(event -> {
            command.requestFocusInWindow();
            command.selectAll();
            command.copy();
        });
        panel.add(command, BorderLayout.CENTER);
        panel.add(copy, BorderLayout.LINE_END);
        return panel;
    }

    /**
     * @return the return status of this dialog - one of RET_OK or RET_CANCEL
     */
    public int getReturnStatus() {
        return returnStatus;
    }

    /**
     * This method is called from within the constructor to initialize the form.
     * WARNING: Do NOT modify this code. The content of this method is always
     * regenerated by the Form Editor.
     */
    @SuppressWarnings("unchecked")
    // <editor-fold defaultstate="collapsed" desc="Generated Code">//GEN-BEGIN:initComponents
    private void initComponents() {

        closeB = new javax.swing.JButton();
        downloadInstallB = new javax.swing.JButton();
        checkFreqP = new javax.swing.JPanel();
        msgPanel = new javax.swing.JPanel();

        setMinimumSize(new java.awt.Dimension(300, 200));
        addWindowListener(new java.awt.event.WindowAdapter() {
            public void windowClosing(java.awt.event.WindowEvent evt) {
                closeDialog(evt);
            }
        });

        closeB.setText("Close");
        closeB.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                closeBActionPerformed(evt);
            }
        });

        downloadInstallB.setText("Download and install");
        downloadInstallB.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                downloadInstallBActionPerformed(evt);
            }
        });

        checkFreqP.setBorder(javax.swing.BorderFactory.createTitledBorder("Check frequency"));
        checkFreqP.setLayout(new javax.swing.BoxLayout(checkFreqP, javax.swing.BoxLayout.Y_AXIS));

        msgPanel.setLayout(new java.awt.BorderLayout());

        javax.swing.GroupLayout layout = new javax.swing.GroupLayout(getContentPane());
        getContentPane().setLayout(layout);
        layout.setHorizontalGroup(
            layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGroup(layout.createSequentialGroup()
                .addContainerGap()
                .addGroup(layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                    .addGroup(javax.swing.GroupLayout.Alignment.TRAILING, layout.createSequentialGroup()
                        .addComponent(msgPanel, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE)
                        .addContainerGap())
                    .addGroup(javax.swing.GroupLayout.Alignment.TRAILING, layout.createSequentialGroup()
                        .addGroup(layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                            .addComponent(checkFreqP, javax.swing.GroupLayout.DEFAULT_SIZE, 386, Short.MAX_VALUE)
                            .addGroup(layout.createSequentialGroup()
                                .addGap(0, 0, Short.MAX_VALUE)
                                .addComponent(downloadInstallB)
                                .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                                .addComponent(closeB, javax.swing.GroupLayout.PREFERRED_SIZE, 112, javax.swing.GroupLayout.PREFERRED_SIZE)))
                        .addGap(14, 14, 14))))
        );
        layout.setVerticalGroup(
            layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGroup(javax.swing.GroupLayout.Alignment.TRAILING, layout.createSequentialGroup()
                .addContainerGap()
                .addComponent(msgPanel, javax.swing.GroupLayout.DEFAULT_SIZE, 117, Short.MAX_VALUE)
                .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.UNRELATED)
                .addComponent(checkFreqP, javax.swing.GroupLayout.PREFERRED_SIZE, 121, javax.swing.GroupLayout.PREFERRED_SIZE)
                .addGap(18, 18, 18)
                .addGroup(layout.createParallelGroup(javax.swing.GroupLayout.Alignment.BASELINE)
                    .addComponent(closeB)
                    .addComponent(downloadInstallB))
                .addContainerGap())
        );

        getRootPane().setDefaultButton(closeB);

        pack();
    }// </editor-fold>//GEN-END:initComponents

    private void closeBActionPerformed(java.awt.event.ActionEvent evt) {//GEN-FIRST:event_closeBActionPerformed
        doClose(RET_OK);
    }//GEN-LAST:event_closeBActionPerformed

    private void downloadInstallBActionPerformed(java.awt.event.ActionEvent evt) {
        java.awt.Frame parent = (java.awt.Frame) getParent();
        doClose(RET_OK);
        if (updater != null) {
            updater.launchUpdateDownloader(parent instanceof javax.swing.JFrame ? (javax.swing.JFrame) parent : null);
        }
    }

    /**
     * Closes the dialog
     */
    private void closeDialog(java.awt.event.WindowEvent evt) {//GEN-FIRST:event_closeDialog
        doClose(RET_CANCEL);
    }//GEN-LAST:event_closeDialog
    
    private void doClose(int retStatus) {
        returnStatus = retStatus;
        setVisible(false);
        dispose();
    }

    /**
     * @param args the command line arguments
     */
    public static void main(String args[]) {
        /* Set the Nimbus look and feel */
        //<editor-fold defaultstate="collapsed" desc=" Look and feel setting code (optional) ">
        /* If Nimbus (introduced in Java SE 6) is not available, stay with the default look and feel.
         * For details see http://download.oracle.com/javase/tutorial/uiswing/lookandfeel/plaf.html 
         */
        try {
            for (javax.swing.UIManager.LookAndFeelInfo info : javax.swing.UIManager.getInstalledLookAndFeels()) {
                if ("Nimbus".equals(info.getName())) {
                    javax.swing.UIManager.setLookAndFeel(info.getClassName());
                    break;
                }
            }
        } catch (ClassNotFoundException ex) {
            java.util.logging.Logger.getLogger(JaerUpdaterInstall4jDialog.class.getName()).log(java.util.logging.Level.SEVERE, null, ex);
        } catch (InstantiationException ex) {
            java.util.logging.Logger.getLogger(JaerUpdaterInstall4jDialog.class.getName()).log(java.util.logging.Level.SEVERE, null, ex);
        } catch (IllegalAccessException ex) {
            java.util.logging.Logger.getLogger(JaerUpdaterInstall4jDialog.class.getName()).log(java.util.logging.Level.SEVERE, null, ex);
        } catch (javax.swing.UnsupportedLookAndFeelException ex) {
            java.util.logging.Logger.getLogger(JaerUpdaterInstall4jDialog.class.getName()).log(java.util.logging.Level.SEVERE, null, ex);
        }
        //</editor-fold>
        //</editor-fold>

        /* Create and display the dialog */
        java.awt.EventQueue.invokeLater(new Runnable() {
            public void run() {
                JaerUpdaterInstall4jDialog dialog = new JaerUpdaterInstall4jDialog(new javax.swing.JFrame(), new JaerUpdaterInstall4j(), new MessageWithLink("test message"));
                dialog.addWindowListener(new java.awt.event.WindowAdapter() {
                    @Override
                    public void windowClosing(java.awt.event.WindowEvent e) {
                        System.exit(0);
                    }
                });
                dialog.setVisible(true);
            }
        });
    }

    // Variables declaration - do not modify//GEN-BEGIN:variables
    private javax.swing.JPanel checkFreqP;
    private javax.swing.JButton closeB;
    private javax.swing.JButton downloadInstallB;
    private javax.swing.JPanel msgPanel;
    // End of variables declaration//GEN-END:variables

    private int returnStatus = RET_CANCEL;

}
