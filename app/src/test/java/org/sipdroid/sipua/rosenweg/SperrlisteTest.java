package org.sipdroid.sipua.rosenweg;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SperrlisteTest {
	@Test
	public void begleitAppIstGesperrt() {
		assertTrue(Sperrliste.gesperrt("ch.rosenweg4303.anmeldung"));
		assertFalse(Sperrliste.erlaubt("ch.rosenweg4303.anmeldung"));
	}

	@Test
	public void andereRosenwegAppsBleibenErlaubt() {
		assertFalse(Sperrliste.gesperrt("ch.rosenweg4303.telefon"));
		assertFalse(Sperrliste.gesperrt("ch.rosenweg4303.anmeldung.test"));
		assertFalse(Sperrliste.gesperrt(null));
		assertTrue(Sperrliste.erlaubt("ch.rosenweg4303.home"));
	}

	@Test
	public void aktionNurAlsDeviceOwnerUndWennDa() {
		assertEquals(Sperrliste.Aktion.NICHTS, Sperrliste.aktion(false, true, true, false));
		assertEquals(Sperrliste.Aktion.NICHTS, Sperrliste.aktion(true, false, true, false));
		assertEquals(Sperrliste.Aktion.ENTFERNEN, Sperrliste.aktion(true, true, true, false));
	}

	@Test
	public void ausblendenWennEntfernenScheitert() {
		assertEquals(Sperrliste.Aktion.AUSBLENDEN, Sperrliste.aktion(true, true, true, true));
		assertEquals(Sperrliste.Aktion.NICHTS, Sperrliste.aktion(true, true, false, true));
	}
}
