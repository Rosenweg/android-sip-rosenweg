package org.sipdroid.sipua.rosenweg;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Rosenweg Browser loest Chrome als Standardbrowser ab und loescht beim Abmelden selbst. */
public class BrowserRangTest {
	@Test
	public void rosenwegBrowserVorChrome() {
		assertEquals("ch.rosenweg4303.browser", Sperre.BROWSER_RANG[0]);
		assertEquals("com.android.chrome", Sperre.BROWSER_RANG[1]);
		assertTrue(Sperre.istBrowserKandidat("ch.rosenweg4303.browser"));
		assertTrue(Sperre.istBrowserKandidat("com.android.chrome"));
		assertFalse(Sperre.istBrowserKandidat("org.mozilla.firefox"));
	}

	@Test
	public void browserLoeschtSelbst() {
		assertEquals("ch.rosenweg4303.browser.rosenweg.loeschen", Katalog.LOESCHT_SELBST.get("ch.rosenweg4303.browser"));
		assertEquals("ch.rosenweg4303.messages.rosenweg.loeschen", Katalog.LOESCHT_SELBST.get("ch.rosenweg4303.messages"));
	}

	@Test
	public void browserNichtUnterFremdenBrowsern() {
		for (String p : Katalog.BROWSER_DATEN) assertFalse(p.startsWith("ch.rosenweg4303."));
	}
}
