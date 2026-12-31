package main

import (
	"encoding/binary"
	"os"
	"testing"
)

func field(n int, v []byte) []byte {
	b := binary.AppendUvarint(nil, uint64(n<<3|2))
	return append(binary.AppendUvarint(b, uint64(len(v))), v...)
}

// saveTFRecord writes articles in the format Wikipedia is downloaded in.
func saveTFRecord(t *testing.T, filePath string, articles map[string]string) {
	t.Helper()
	var everything []byte
	for title, text := range articles {
		var fs []byte
		for k, v := range map[string]string{"title": title, "text": text} {
			fs = append(fs, field(1, append(field(1, []byte(k)), field(2, field(1, field(1, []byte(v))))...))...)
		}
		ex := field(1, fs)
		cab := make([]byte, 12)
		binary.LittleEndian.PutUint64(cab, uint64(len(ex)))
		everything = append(append(append(everything, cab...), ex...), 0, 0, 0, 0)
	}
	if err := os.WriteFile(filePath, everything, 0o600); err != nil {
		t.Fatal(err)
	}
}
