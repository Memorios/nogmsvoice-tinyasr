package io.github.mrpitonych.nogmsvoice;

import java.util.Arrays;
import java.util.List;

/**
 * tinyasr model packs from TelegramMessenger/TinyASR (HuggingFace, models/*.tzf.gz).
 * Sizes are the gzipped file and the expanded .tzf, measured from the downloads.
 * The en-fa pack is bundled in the assets; the others download on demand.
 */
final class PackCatalog {
    static final String DEFAULT_PACK = "en-fa";
    static final String BASE_URL = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/";

    private PackCatalog() {}

    static final class Pack {
        final String id;
        final List<String> langs;
        final int gzBytes;
        final int expandedBytes;

        Pack(String id, String langs, int gzBytes, int expandedBytes) {
            this.id = id;
            this.langs = Arrays.asList(langs.split(","));
            this.gzBytes = gzBytes;
            this.expandedBytes = expandedBytes;
        }
    }

    static final Pack[] PACKS = {
        new Pack("en-fa", "fa,en", 30111631, 34619127),
        new Pack("fa", "fa", 35815690, 40114515),
        new Pack("en-ru-uk", "en,ru,uk", 33400935, 38257705),
        new Pack("en-es-it-pt", "en,es,it,pt", 32201841, 36923569),
        new Pack("fr-de", "fr,de", 32274593, 37013290),
    };

    static boolean isKnown(String id) {
        for (Pack pack : PACKS) if (pack.id.equals(id)) return true;
        return false;
    }

    static Pack pack(String id) {
        for (Pack pack : PACKS) if (pack.id.equals(id)) return pack;
        return PACKS[0];
    }

    static String[] ids() {
        String[] ids = new String[PACKS.length];
        for (int i = 0; i < PACKS.length; i++) ids[i] = PACKS[i].id;
        return ids;
    }

    static String url(String id) {
        return BASE_URL + id + ".tzf.gz";
    }
}
