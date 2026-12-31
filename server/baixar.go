package main

import (
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
)

// Simple English Wikipedia of June 2023, as TensorFlow Datasets publishes it. The text is CC BY-SA, by Wikipedia's authors.
const (
	wikipedia         = "https://storage.googleapis.com/tfds-data/datasets/wikipedia/20230601.simple/1.0.0/wikipedia-train.tfrecord-%05d-of-00004"
	partesDaWikipedia = 4
)

// baixarWikipedia brings the library's source files into the folder and returns their paths.
func baixarWikipedia(pasta string) ([]string, error) {
	var r []string
	for i := range partesDaWikipedia {
		fmt.Printf("Downloading Simple English Wikipedia, part %d of %d.\n", i+1, partesDaWikipedia)
		destino := filepath.Join(pasta, fmt.Sprintf("wikipedia-%d.tfrecord", i))
		r = append(r, destino)
		if err := baixar(fmt.Sprintf(wikipedia, i), destino); err != nil {
			for _, f := range r {
				os.Remove(f)
			}
			return nil, err
		}
	}
	return r, nil
}

func baixar(origem, destino string) error {
	resp, err := http.Get(origem)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("the download answered %s", resp.Status)
	}
	f, err := os.Create(destino)
	if err != nil {
		return err
	}
	n, err := io.Copy(f, resp.Body)
	if e := f.Close(); err == nil {
		err = e
	}
	if err == nil && resp.ContentLength >= 0 && n != resp.ContentLength {
		err = fmt.Errorf("the download stopped at %d of %d bytes", n, resp.ContentLength)
	}
	return err
}
