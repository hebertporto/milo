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
	wikipedia      = "https://storage.googleapis.com/tfds-data/datasets/wikipedia/20230601.simple/1.0.0/wikipedia-train.tfrecord-%05d-of-00004"
	wikipediaParts = 4
)

// downloadWikipedia brings the library's source files into the folder and returns their paths.
func downloadWikipedia(folder string) ([]string, error) {
	var r []string
	for i := range wikipediaParts {
		fmt.Printf("Downloading Simple English Wikipedia, part %d of %d.\n", i+1, wikipediaParts)
		destination := filepath.Join(folder, fmt.Sprintf("wikipedia-%d.tfrecord", i))
		r = append(r, destination)
		if err := download(fmt.Sprintf(wikipedia, i), destination); err != nil {
			for _, f := range r {
				os.Remove(f)
			}
			return nil, err
		}
	}
	return r, nil
}

func download(origin, destination string) error {
	resp, err := http.Get(origin)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("the download answered %s", resp.Status)
	}
	f, err := os.Create(destination)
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
