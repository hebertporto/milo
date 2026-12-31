package main

import (
	"encoding/binary"
	"os"
	"testing"
)

func campo(n int, v []byte) []byte {
	b := binary.AppendUvarint(nil, uint64(n<<3|2))
	return append(binary.AppendUvarint(b, uint64(len(v))), v...)
}

// gravarTFRecord writes articles in the format Wikipedia is downloaded in.
func gravarTFRecord(t *testing.T, caminho string, artigos map[string]string) {
	t.Helper()
	var tudo []byte
	for titulo, texto := range artigos {
		var fs []byte
		for k, v := range map[string]string{"title": titulo, "text": texto} {
			fs = append(fs, campo(1, append(campo(1, []byte(k)), campo(2, campo(1, campo(1, []byte(v))))...))...)
		}
		ex := campo(1, fs)
		cab := make([]byte, 12)
		binary.LittleEndian.PutUint64(cab, uint64(len(ex)))
		tudo = append(append(append(tudo, cab...), ex...), 0, 0, 0, 0)
	}
	if err := os.WriteFile(caminho, tudo, 0o600); err != nil {
		t.Fatal(err)
	}
}
