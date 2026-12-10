package org.sipdroid.sipua.rosenweg;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Katalog.bestaetigt: Antwort der App auf call("gewischt") beim Abmelden. */
public class SelbstLoeschenBestaetigungTest {
	private static final long START = 1_700_000_000_000L;

	@Test
	public void loeschenNachDemAbmeldenGilt() {
		assertTrue(Katalog.bestaetigt(true, START, START));
		assertTrue(Katalog.bestaetigt(true, START + 1500, START));
	}

	@Test
	public void frueheresLoeschenGiltNicht() {
		// vorige Abmeldung im selben Prozess, auch knapp davor
		assertFalse(Katalog.bestaetigt(true, START - 1, START));
		assertFalse(Katalog.bestaetigt(true, START - 1500, START));
		assertFalse(Katalog.bestaetigt(true, START - 3_600_000L, START));
	}

	@Test
	public void ohneOkOderZeitKomplettLoeschen() {
		assertFalse(Katalog.bestaetigt(false, START + 100, START));
		assertFalse(Katalog.bestaetigt(true, 0, START));
		assertFalse(Katalog.bestaetigt(false, 0, START));
	}
}
