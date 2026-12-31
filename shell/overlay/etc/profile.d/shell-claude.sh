# A new terminal opens Claude by itself when it is not open yet. /exit leaves it for this plain terminal, where `claude` opens it again;
# after that it stays closed until the app starts anew. Never by itself:  touch ~/.no-claude
case $- in
	*i*) [ -n "$BASH_VERSION" ] && [ -z "$SHELL_OPENED" ] && [ ! -e "$HOME/.no-claude" ] && PROMPT_COMMAND=_shell_claude ;; # when all else is read
esac
export SHELL_OPENED=1 # a shell in this one is not a new terminal
_shell_claude() { unset PROMPT_COMMAND; unset -f _shell_claude; SHELL_AUTO=1 claude; }
