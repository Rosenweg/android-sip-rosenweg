package org.sipdroid.sipua.rosenweg;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class GeraetenameTest {
	@Test
	public void nameDerNebenstelleBleibtLesbar() {
		assertEquals("Rosenweg Smartphone 3", Geraetename.ausAnlage("Rosenweg Smartphone 3"));
		assertEquals("Buero Praesident", Geraetename.ausAnlage("Büro Präsident"));
		assertEquals("Smartphone 3 2104", Geraetename.ausAnlage("  Smartphone 3 (2104)  "));
	}

	@Test
	public void shellZeichenKommenNieDurch() {
		assertEquals("x reboot", Geraetename.ausAnlage("x'; reboot; '"));
		assertEquals("a b c", Geraetename.ausAnlage("a$(b)`c`"));
		assertEquals("", Geraetename.ausAnlage("';|&"));
		assertEquals("", Geraetename.ausAnlage(null));
	}

	@Test
	public void zuLangeNamenWerdenGekuerzt() {
		String n = Geraetename.ausAnlage("Rosenweg Smartphone im Keller von Haus 13 links");
		// nach 30 Zeichen abgeschnitten, das Leerzeichen am Ende fällt weg
		assertEquals("Rosenweg Smartphone im Keller", n);
		assertEquals("Rosenweg Smartphone im Keller1", Geraetename.ausAnlage("Rosenweg Smartphone im Keller13"));
	}

	@Test
	public void befehlNurWennNoetigUndUnbedenklich() {
		assertEquals("settings put global device_name 'Rosenweg Smartphone 3';",
				Geraetename.befehl("Rosenweg Smartphone 3", "Galaxy XCover 4"));
		assertEquals("", Geraetename.befehl("Rosenweg Smartphone 3", "Rosenweg Smartphone 3"));
		assertEquals("", Geraetename.befehl("", "Galaxy A15 5G"));
		assertEquals("", Geraetename.befehl("x'; reboot; '", "Galaxy A15 5G"));
		assertEquals("settings put global device_name 'Nebenstelle 2104';", Geraetename.befehl("Nebenstelle 2104", null));
	}
}
