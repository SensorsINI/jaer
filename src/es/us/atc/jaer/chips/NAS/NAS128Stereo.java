/*
 * CochleaAMS1c.java
 *
 * Created on November 7, 2006, 11:29 AM
 *
 * To change this template, choose Tools | Template Manager
 * and open the template in the editor.
 *
 *
 *Copyright November 7, 2006 Tobi Delbruck, Inst. of Neuroinformatics, UNI-ETH Zurich
 */
package es.us.atc.jaer.chips.NAS;


import ch.unizh.ini.jaer.chip.cochlea.CochleaAMSEvent;
import ch.unizh.ini.jaer.chip.cochlea.CochleaChip;
import java.awt.Color;

import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.chip.TypedEventExtractor;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.OutputEventIterator;
import net.sf.jaer.eventprocessing.filter.RefractoryFilter;
import net.sf.jaer.graphics.AEChipRenderer;
import ch.unizh.ini.jaer.projects.cochsoundloc.ITDFilter;

/**
 * Stereo NAS with 64 channels per ear. Events carry an ear, channel and spike polarity.
 *
 * @author tobi
 */
public class NAS128Stereo extends CochleaChip {

	static int displayChannel(int address) {
		return (address & 0xfe) >>> 1;
	}

	/** Creates a stereo NAS chip. */
	public NAS128Stereo() {
		setName("NAS128Stereo");
		setSizeX(128);
		setSizeY(16); // 4+4 cells/channel * 2 ears
		setNumCellTypes(16); // right,left cochlea plus lpf,bpf type of ganglion cell * 4 cells of each type=16
		setEventExtractor(new Extractor(this));
		setBiasgen(null);
		setEventClass(CochleaAMSEvent.class);
		setRenderer(new Renderer(this));
		addDefaultEventFilter(RefractoryFilter.class);
                getCanvas().addDisplayMethod(new CochleaGramNASDisplayMethod(getCanvas()));
                getCanvas().addDisplayMethod(new SonoGramDisplayMethod(getCanvas()));
                getCanvas().addDisplayMethod(new PhaseLockDisplayMethod(getCanvas()));


	}

	public class Renderer extends AEChipRenderer {
		private boolean didit = false;

		public Renderer(AEChip chip) {
			super(chip);
		}

		@Override
		protected void checkTypeColors(int numCellTypes) {
			if (didit) {
				return;
			}
			didit = true;
			super.checkTypeColors(numCellTypes);
			Color[] colors = { Color.green, Color.red, Color.green, Color.red };
			int ind = 0;
			for (int i = 0; i < 4; i++) {
				for (int j = 0; j < 4; j++) {
					colors[i].getRGBColorComponents(typeColorRGBComponents[ind++]);
				}
			}
		}
	}

	/**
	 * Decodes the low eight address bits: bit 7 is the ear (0 left, 1 right),
	 * bits 6:1 are the channel within the ear, and bit 0 is spike polarity.
	 * OKAERTool input-port bits, when present, remain in the raw address.
	 */
	public class Extractor extends TypedEventExtractor implements java.io.Serializable {

		public Extractor(AEChip chip) {
			super(chip);
			// setEventClass(CochleaAMSEvent.class);
			// setXmask((short)(63<<2)); // tap bits are bits 2-7
			// setXshift((byte)2); // shift them right to get back to 0-63 after AND masking
			// setYmask((short)0x300); // we don't need y or type because these are overridden below
			// setYshift((byte)8);
			// setTypemask((short)2);
			// setTypeshift((byte)0);
			// setFliptype(true); // no 'type' so make all events have type 1=on type
		}

		/**
		 * Extracts the meaning of the raw events. This form is used to supply an output packet. This method is used for
		 * real time
		 * event filtering using a buffer of output events local to data acquisition. An AEPacketRaw may contain
		 * multiple events,
		 * not all of them have to sent out as EventPackets. An AEPacketRaw is a set(!) of addresses and corresponding
		 * timing moments.
		 *
		 * A first filter (independent from the other ones) is implemented by subSamplingEnabled and
		 * getSubsampleThresholdEventCount.
		 * The latter may limit the amount of samples in one package to say 50,000. If there are 160,000 events and
		 * there is a sub sample
		 * threshold of 50,000, a "skip parameter" set to 3. Every so now and then the routine skips with 4, so we end
		 * up with 50,000.
		 * It's an approximation, the amount of events may be less than 50,000. The events are extracted uniform from
		 * the input.
		 *
		 * @param in
		 *            the raw events, can be null
		 * @param out
		 *            the processed events. these are partially processed in-place. empty packet is returned if null is
		 *            supplied as input.
		 */
		@Override
		synchronized public void extractPacket(AEPacketRaw in, EventPacket out) {
			out.clear();
			if (in == null) {
				return;
			}
			int n = in.getNumEvents(); // addresses.length;

			int skipBy = 1, incEach = 0, j = 0;
			if (isSubSamplingEnabled()) {
				int threshold = getSubsampleThresholdEventCount();
				skipBy = n / threshold;
				int remainder = n % threshold;
				if (skipBy > 0 && remainder > 0) {
					incEach = threshold / remainder;
				}
			}
			if (skipBy == 0) {
				incEach = 0;
				skipBy = 1;
			}

			int[] a = in.getAddresses();
			int[] timestamps = in.getTimestamps();
			boolean hasTypes = false;
			if (getChip() != null) {
				hasTypes = getChip().getNumCellTypes() > 1;
			}
			OutputEventIterator<?> outItr = out.outputIterator();
			for (int i = 0; i < n; i += skipBy) {
				int addr = a[i];
				CochleaAMSEvent e = (CochleaAMSEvent) outItr.nextOutput();
				e.address = addr;
				e.timestamp = (timestamps[i]);
				e.x = getXFromAddress(addr);
				e.y = getYFromAddress(addr);
				e.type = getTypeFromAddress(addr);
				j++;
				if (j == incEach) {
					j = 0;
					i++;
				}
				// System.out.println("a="+a[i]+" t="+e.timestamp+" x,y="+e.x+","+e.y);
			}
		}

		/**
		 * Overrides default extractor so that cochlea channels are returned,
		 * numbered from x=0 (base, high frequencies, input end) to x=63 (apex, low frequencies).
		 *
		 * @param addr
		 *            raw address.
		 * @return channel, from 0 to 63.
		 */
		@Override
		public short getXFromAddress(int addr) {
			short tap = (short) ((addr & 0x7e) >>> 1);
			return tap;
		}

		/**
		 * Encodes the ear in the type bit used by CochleaAMSEvent.
		 *
		 * @param addr
		 *            the raw address.
		 * @return the type
		 */
		@Override
		public byte getTypeFromAddress(int addr) {

			return (byte) ((addr & 0x80) >>> 5);
		}

		/**
		 * Overrides default extractor to spread all outputs from a tap (left/right, ganglion cell, LPF/HPF) into a
		 * single y address that can be displayed in the 2d histogram.
		 * The y returned goes like this from 0-15: left LPF(4) right LPF(4) left BPF(4) right BPF(4). Eech group of 4
		 * ganglion cells goes
		 * from Vth1 to Vth4.
		 *
		 * @param addr
		 *            the raw address
		 * @return the Y address
		 */
		@Override
		public short getYFromAddress(int addr) {
			// int gangCell=(addr&0x300)>>>8; // each tap has 8 ganglion cells, 4 of each of LPF/BPF type
			// int lpfBpf=(addr&0x01)<<2; // lowpass/bandpass ganglion cell type
			// int leftRight=(addr&0x02)<<2; // left/right cochlea. see javadoc jpg scan for layout
			// short v=(short)(gangCell+lpfBpf+leftRight);
/*			int lpfBpf = (addr & 0x01) << 3; // LPF=8 BPF=0 ganglion cell type
			int rightLeft = (addr & 0x02) << 1; // right=4 left=0 cochlea
			int thr = (0x300 & addr) >> 8; // thr=0 to 4
			short v = (short) (lpfBpf + rightLeft + thr);
                        return v;*/
                        return 0;
//			return (short)((addr&0x01)<<2);
		}
	}

}
