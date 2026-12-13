package org.sipdroid.sipua.rosenweg;

/**
 * Der Name, unter dem sich ein geteiltes Telefon im Netz zeigt (Android: "Gerätename",
 * Einstellung global device_name – daraus macht Samsung auch den Namen in der DHCP-Anfrage).
 *
 * Ab Werk heissen alle gleich ("Galaxy A15 5G", "Galaxy XCover 4"). Auf dem Router und in
 * UniFi ist dann nicht zu sehen, welches Telefon welches ist (Stefan 13.12.2026). Darum
 * bekommt jedes den Namen seiner Nebenstelle aus der Anlage, z.B. "Rosenweg Smartphone 3".
 *
 * Gesetzt wird er in {@link AdbSelbst#einstellungenPruefen} über den eigenen adb-Zugang;
 * der Name landet dort in einer Shell-Zeile, deshalb hier nur unbedenkliche Zeichen.
 */
final class Geraetename {
	static final int MAX = 30;

	private Geraetename() {}

	/**
	 * Name der Nebenstelle -> Gerätename: Umlaute ausgeschrieben, sonst nur Buchstaben,
	 * Ziffern, Leerzeichen und Bindestrich; mehrfache Leerzeichen zusammengezogen.
	 * Leer, wenn nichts Brauchbares übrig bleibt (dann wird nichts gesetzt).
	 */
	static String ausAnlage(String name) {
		if (name == null) return "";
		String s = name.replace("ä", "ae").replace("ö", "oe").replace("ü", "ue")
				.replace("Ä", "Ae").replace("Ö", "Oe").replace("Ü", "Ue").replace("ß", "ss");
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			boolean gut = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-';
			if (gut) b.append(c);
			else if (b.length() > 0 && b.charAt(b.length() - 1) != ' ') b.append(' ');
		}
		String r = b.toString().trim();
		if (r.length() > MAX) r = r.substring(0, MAX).trim();
		return r;
	}

	/** Die Shell-Zeile zum Setzen, oder leer, wenn der Name schon stimmt oder unbrauchbar ist. */
	static String befehl(String soll, String ist) {
		if (soll == null || soll.isEmpty() || soll.equals(ist)) return "";
		if (!soll.matches("[A-Za-z0-9 -]{1," + MAX + "}")) return "";
		return "settings put global device_name '" + soll + "';";
	}
}
