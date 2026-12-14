package lyrics

import "testing"

func TestCleanScrapedTranslationStripsQQNoiseAndPlaceholders(t *testing.T) {
	primary := "[00:00.00]Lemon - 米津玄師\n[00:01.13]夢ならばどれほどよかったでしょう\n[00:06.95]未だにあなたのことを夢にみる"
	raw := "[kana:12345]\n[by:translator]\n[00:00.00]//\n[00:01.13]如果这一切都是梦境该有多好\n[00:05.00]   \n[00:06.95]至今仍会在梦中与你相见"

	got := CleanScrapedTranslation(primary, raw)
	want := "[00:01.13]如果这一切都是梦境该有多好\n[00:06.95]至今仍会在梦中与你相见"
	if got != want {
		t.Fatalf("CleanScrapedTranslation() =\n%q\nwant:\n%q", got, want)
	}
}

func TestCleanScrapedTranslationPreservesOffsetTag(t *testing.T) {
	primary := "[00:01.00]Hello"
	raw := "[offset:150]\n[00:01.00]你好"

	got := CleanScrapedTranslation(primary, raw)
	want := "[offset:150]\n[00:01.00]你好"
	if got != want {
		t.Fatalf("CleanScrapedTranslation() = %q, want %q", got, want)
	}
}

func TestCleanScrapedTranslationDropsIdenticalMirrorAndPlaceholderOnly(t *testing.T) {
	primary := "[00:01.00]<00:01.00>还<00:01.30>记<00:01.60>得<00:01.90>"
	if got := CleanScrapedTranslation(primary, "[00:01.00]还记得"); got != "" {
		t.Fatalf("identical translation should be dropped, got %q", got)
	}
	if got := CleanScrapedTranslation(primary, "[00:01.00]//\n[00:02.00]///"); got != "" {
		t.Fatalf("placeholder-only translation should be dropped, got %q", got)
	}
}

func TestValidateTranslationRejectsNullByteAndEmpty(t *testing.T) {
	if err := ValidateTranslation(nil); err != nil {
		t.Fatalf("nil translation should be valid: %v", err)
	}
	empty := "   "
	if err := ValidateTranslation(&empty); err == nil {
		t.Fatal("blank translation pointer should be rejected")
	}
	withNull := "[00:01.00]你好\x00"
	if err := ValidateTranslation(&withNull); err == nil {
		t.Fatal("translation with NUL byte should be rejected")
	}
	valid := "[00:01.00]你好"
	if err := ValidateTranslation(&valid); err != nil {
		t.Fatalf("valid translation rejected: %v", err)
	}
}

func TestCleanScrapedRomanizationStripsQQAINoticeAndPlaceholders(t *testing.T) {
	primary := "[00:00.00]海阔天空 - BEYOND\n[00:19.349]今天我\n[00:22.999]寒夜里看雪飘过"
	raw := "[by:qq]\n[00:00.000]以下音译标注由AI工具生产\n[00:07.256]   \n[00:19.349]gan tin o\n[00:22.999]hon ye lui hon su piu gwo"

	got := CleanScrapedRomanization(primary, raw)
	want := "[00:19.349]gan tin o\n[00:22.999]hon ye lui hon su piu gwo"
	if got != want {
		t.Fatalf("CleanScrapedRomanization() =\n%q\nwant:\n%q", got, want)
	}
}

func TestCleanScrapedRomanizationDropsIdenticalPrimaryMirror(t *testing.T) {
	primary := "[00:01.00]Hello world"
	if got := CleanScrapedRomanization(primary, "[00:01.00]hello world"); got != "" {
		t.Fatalf("identical romanization should be dropped, got %q", got)
	}
}

func TestValidateRomanizationRejectsNullByteAndEmpty(t *testing.T) {
	if err := ValidateRomanization(nil); err != nil {
		t.Fatalf("nil romanization should be valid: %v", err)
	}
	empty := "  \t "
	if err := ValidateRomanization(&empty); err == nil {
		t.Fatal("blank romanization pointer should be rejected")
	}
	withNull := "[00:01.00]gam tin o\x00"
	if err := ValidateRomanization(&withNull); err == nil {
		t.Fatal("romanization with NUL byte should be rejected")
	}
	valid := "[00:01.00]gam tin o"
	if err := ValidateRomanization(&valid); err != nil {
		t.Fatalf("valid romanization rejected: %v", err)
	}
}
