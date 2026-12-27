#pragma once
#include <functional>
#include <string>
// Job and result are JSON. See engine.cpp for the fields. Never throws.
std::string lantern_slice(const std::string& job, std::function<void(int, const std::string&)> progress);
std::string lantern_prepare(const std::string& job, std::function<void(int, const std::string&)> progress);
std::string lantern_orient(const std::string& job, std::function<void(int, const std::string&)> progress);
std::string lantern_describe(const std::string& job); // command line tool only
std::string lantern_inspect(const std::string& job); // command line tool only
void lantern_cancel();
