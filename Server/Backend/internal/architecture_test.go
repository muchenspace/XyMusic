package internal_test

import (
	"go/parser"
	"go/token"
	"io/fs"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
)

func TestCleanArchitectureBoundaries(t *testing.T) {
	forbiddenExact := map[string]struct{}{
		"net/http": {},
	}
	forbiddenPrefixes := []string{
		"github.com/gin-gonic/gin",
		"github.com/jackc/pgx",
		"xymusic/server/internal/adapters",
		"xymusic/server/internal/platform",
		"xymusic/server/internal/transport",
	}

	roots := []string{"modules", "shared"}
	fileSet := token.NewFileSet()
	for _, root := range roots {
		err := filepath.WalkDir(root, func(path string, entry fs.DirEntry, walkErr error) error {
			if walkErr != nil {
				return walkErr
			}
			if entry.IsDir() || !strings.HasSuffix(entry.Name(), ".go") {
				return nil
			}
			file, err := parser.ParseFile(fileSet, path, nil, parser.ImportsOnly)
			if err != nil {
				t.Fatalf("parse imports in %s: %v", path, err)
			}
			for _, spec := range file.Imports {
				importPath, err := strconv.Unquote(spec.Path.Value)
				if err != nil {
					t.Fatalf("unquote import %s in %s: %v", spec.Path.Value, path, err)
				}
				if _, forbidden := forbiddenExact[importPath]; forbidden {
					t.Errorf("forbidden dependency %q imported by %s", importPath, path)
					continue
				}
				for _, prefix := range forbiddenPrefixes {
					if importPath == prefix || strings.HasPrefix(importPath, prefix+"/") {
						t.Errorf("forbidden dependency %q imported by %s", importPath, path)
						break
					}
				}
			}
			return nil
		})
		if err != nil {
			t.Fatalf("walk %s: %v", root, err)
		}
	}
}
