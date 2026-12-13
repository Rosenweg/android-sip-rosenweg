package org.sipdroid.sipua.rosenweg;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class SpezialrouterTest {
	private static byte[] a(int... b) {
		byte[] r = new byte[b.length];
		for (int i = 0; i < b.length; i++) r[i] = (byte) b[i];
		return r;
	}

	@Test
	public void gatewayIstAuchNamensdienst() {
		assertTrue(Spezialrouter.erkannt(a(100, 65, 99, 1), Collections.singletonList(a(100, 65, 99, 1))));
		assertTrue(Spezialrouter.erkannt(a(100, 65, 189, 1), Arrays.asList(a(9, 9, 9, 9), a(100, 65, 189, 1))));
	}

	@Test
	public void siedlungUndFremdeNetzeZaehlenNicht() {
		List<byte[]> anlage = Collections.singletonList(a(100, 64, 2, 1));
		assertFalse(Spezialrouter.erkannt(a(100, 64, 9, 1), anlage));
		assertFalse(Spezialrouter.erkannt(a(192, 168, 1, 1), Collections.singletonList(a(192, 168, 1, 1))));
		assertFalse(Spezialrouter.erkannt(a(100, 65, 99, 1), anlage));
		assertFalse(Spezialrouter.erkannt(a(100, 65, 99, 2), Collections.singletonList(a(100, 65, 99, 2))));
		// 100.65.0.0/24 ist anderweitig belegt, das alte 10.254 gilt nicht mehr
		assertFalse(Spezialrouter.erkannt(a(100, 65, 0, 1), Collections.singletonList(a(100, 65, 0, 1))));
		assertFalse(Spezialrouter.erkannt(a(10, 254, 99, 1), Collections.singletonList(a(10, 254, 99, 1))));
		assertFalse(Spezialrouter.erkannt(a(100, 66, 99, 1), Collections.singletonList(a(100, 66, 99, 1))));
	}

	@Test
	public void ohneUplinkAntwortetDerRouterAufJedenNamen() {
		assertTrue(Spezialrouter.umgeleitet(a(100, 65, 99, 1), a(100, 65, 99, 1)));
		assertFalse(Spezialrouter.umgeleitet(a(100, 65, 99, 1), a(100, 64, 2, 1)));
		assertFalse(Spezialrouter.umgeleitet(a(100, 65, 99, 1), null));
		assertFalse(Spezialrouter.umgeleitet(null, null));
	}

	@Test
	public void unbrauchbareAngaben() {
		assertFalse(Spezialrouter.erkannt(null, Collections.singletonList(a(100, 65, 99, 1))));
		assertFalse(Spezialrouter.erkannt(a(100, 65, 99, 1), null));
		assertFalse(Spezialrouter.erkannt(a(100, 65, 99, 1), Collections.<byte[]>emptyList()));
		assertFalse(Spezialrouter.erkannt(new byte[16], Collections.singletonList(new byte[16])));
	}
}
